// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.contracts.mongodb

import com.mongodb.ConnectionString
import com.mongodb.MongoClientSettings
import com.mongodb.client.MongoClient
import com.mongodb.client.MongoClients
import com.mongodb.client.model.changestream.FullDocument
import io.cratis.arc.rehearsals.RehearsalName
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlay
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlays
import io.cratis.arc.rehearsals.readmodels.withReadModelOverlay
import io.cratis.arc.springdata.mongodb.overlays.MongoReadModelOverlays
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.bson.Document
import org.bson.UuidRepresentation
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.springframework.data.annotation.Id
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.SimpleMongoClientDatabaseFactory
import org.springframework.data.mongodb.core.aggregation.Aggregation
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.data.mongodb.repository.MongoRepository
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory
import org.testcontainers.mongodb.MongoDBContainer
import org.testcontainers.utility.DockerImageName

/**
 * Real-server proof that Spring Data MongoDB reads in a rehearsal or branch see the read models of the rehearsal or
 * branch on top of production's, hide what Chronicle's tombstones record as removed, read production at a branch's fork
 * point, and watch the collections of every layer.
 *
 * The collections and tombstones are laid out the way Chronicle lays them out: `{collection}~{suffix}` next to
 * production's, and `branch-tombstones` (or `branch-tombstones~{branch}`) in the event store database of the layer.
 */
class MongoReadModelOverlayTest {
    @org.springframework.data.mongodb.core.mapping.Document("prices")
    data class Price(@Id val id: String, val product: String, val amount: Int)

    interface Prices : MongoRepository<Price, String> {
        fun findByProduct(product: String): List<Price>
        fun findByAmountGreaterThan(amount: Int, pageable: org.springframework.data.domain.Pageable): org.springframework.data.domain.Page<Price>
    }

    private val staging = RehearsalName("Staging")

    @Test
    fun `production reads production only`() {
        val store = seededStore()
        assertEquals(setOf("a", "b", "c"), store.template.findAll(Price::class.java, COLLECTION).map { it.id }.toSet())
    }

    @Test
    fun `a rehearsal reads its own read models over production and hides what it removed`() {
        val store = seededStore()
        store.collection("$COLLECTION~staging").insertMany(listOf(price("b", "rehearsed", 25), price("d", "new", 40)))
        store.tombstone("${store.name}+es+Default~staging", "branch-tombstones", "staging", "c")

        ReadModelOverlays.enter(ReadModelOverlay.forRehearsal(staging)).use {
            val prices = store.repository()
            assertEquals(
                listOf(Price("a", "milk", 10), Price("b", "rehearsed", 25), Price("d", "new", 40)),
                prices.findAll(Sort.by("id"))
            )
            assertEquals(3, prices.count())
            assertFalse(prices.existsById("c"))
            assertEquals(listOf(Price("b", "rehearsed", 25)), prices.findByProduct("rehearsed"))
            assertTrue(prices.findByProduct("bread").isEmpty(), "A document the rehearsal changed was filtered on production's version.")
            val page = prices.findByAmountGreaterThan(15, PageRequest.of(0, 1, Sort.by("amount")))
            assertEquals(2, page.totalElements)
            assertEquals(listOf(Price("b", "rehearsed", 25)), page.content)
            assertEquals(Price("d", "new", 40), store.template.findById("d", Price::class.java, COLLECTION))
            assertEquals(
                listOf("milk", "new", "rehearsed"),
                store.template.findDistinct(Query(), "product", COLLECTION, String::class.java).sorted()
            )
            val total = store.template.aggregate(
                Aggregation.newAggregation(Aggregation.group().sum("amount").`as`("total")),
                COLLECTION,
                Document::class.java
            ).uniqueMappedResult
            assertEquals(75, (total!!["total"] as Number).toInt())
        }
    }

    @Test
    fun `writes in a rehearsal go to production's collection`() {
        val store = seededStore()
        ReadModelOverlays.enter(ReadModelOverlay.forRehearsal(staging)).use {
            store.template.insert(Price("e", "written", 1), COLLECTION)
        }
        assertNotNull(store.collection(COLLECTION).find(Document("_id", "e")).first())
        assertEquals(0, store.collection("$COLLECTION~staging").countDocuments())
    }

    @Test
    fun `a branch of production reads production at its fork point with its own removals`() {
        val store = seededStore()
        store.collection(COLLECTION).insertOne(price("late", "after-fork", 5).append("__lastHandledEventSequenceNumber", 20L))
        val overlay = ReadModelOverlay.forBranch("a", null, 10)
        store.collection("$COLLECTION~zklycewkdo").insertOne(price("a", "branched", 11))
        store.tombstone("${store.name}+es+Default", "branch-tombstones~zklycewkdo", "zklycewkdo", "b")

        val seen = runBlocking {
            withReadModelOverlay(overlay) {
                withContext(Dispatchers.IO) { store.template.find(Query().with(Sort.by("id")), Price::class.java, COLLECTION) }
            }
        }

        assertEquals(listOf(Price("a", "branched", 11), Price("c", "eggs", 30)), seen)
        assertEquals(4, store.template.count(Query(), COLLECTION))
    }

    @Test
    fun `a branch of a rehearsal reads the branch over the live rehearsal over production`() {
        val store = seededStore()
        store.collection("$COLLECTION~staging").insertMany(listOf(price("a", "rehearsed", 12), price("d", "rehearsal-only", 40)))
        store.collection("$COLLECTION~staging~hrjj3msa7y").insertOne(price("d", "branched", 41))
        store.tombstone("${store.name}+es+Default~staging", "branch-tombstones~hrjj3msa7y", "staging~hrjj3msa7y", "c")
        store.tombstone("${store.name}+es+Default~staging", "branch-tombstones", "staging", "b")

        val overlay = ReadModelOverlay.forBranch("simulation-1", staging)
        ReadModelOverlays.enter(overlay).use {
            assertEquals(
                listOf(Price("a", "rehearsed", 12), Price("d", "branched", 41)),
                store.template.find(Query(Criteria.where("amount").gt(0)).with(Sort.by("id")), Price::class.java, COLLECTION)
            )
        }
    }

    @Test
    fun `the tombstones of a tenant are read from the tenant's namespace`() {
        val store = seededStore(tenant = "tenant-a")
        store.tombstone("${store.eventStore}+es+tenant-a~staging", "branch-tombstones", "staging", "a")

        ReadModelOverlays.enter(ReadModelOverlay.forRehearsal(staging)).use {
            assertEquals(listOf("b", "c"), store.template.findAll(Price::class.java, COLLECTION).map { it.id }.sorted())
        }
    }

    @Test
    fun `a change stream in a rehearsal sees changes to the rehearsal's collection`() {
        val store = seededStore()
        ReadModelOverlays.enter(ReadModelOverlay.forRehearsal(staging)).use {
            val cursor = store.template.getCollection(COLLECTION).watch()
                .fullDocument(FullDocument.UPDATE_LOOKUP)
                .maxAwaitTime(200, TimeUnit.MILLISECONDS)
                .cursor()
            cursor.use {
                store.collection("$COLLECTION~staging").insertOne(price("z", "rehearsed", 1))
                var change = cursor.tryNext()
                var attempts = 0
                while (change == null && attempts++ < 50) change = cursor.tryNext()
                assertEquals("$COLLECTION~staging", change?.namespace?.collectionName)
            }
        }
    }

    private fun seededStore(tenant: String? = null): Store {
        val eventStore = "Shop" + UUID.randomUUID().toString().replace("-", "").take(8)
        val store = Store(eventStore, tenant)
        store.collection(COLLECTION).insertMany(
            listOf(price("a", "milk", 10), price("b", "bread", 20), price("c", "eggs", 30).append("__lastHandledEventSequenceNumber", 3L))
        )
        return store
    }

    private fun price(id: String, product: String, amount: Int) =
        Document("_id", id).append("product", product).append("amount", amount)

    private class Store(val eventStore: String, tenant: String?) {
        val name: String = if (tenant == null) eventStore else "$eventStore+$tenant"
        private val factory = MongoReadModelOverlays.wrap(SimpleMongoClientDatabaseFactory(client, name))
        val template = MongoTemplate(factory)

        fun collection(collection: String) = client.getDatabase(name).getCollection(collection)

        fun repository(): Prices = MongoRepositoryFactory(template).getRepository(Prices::class.java)

        fun tombstone(database: String, collection: String, suffix: String, key: String) {
            client.getDatabase(database).getCollection(collection).insertOne(
                Document("suffix", suffix).append("container", COLLECTION).append("key", key)
            )
        }
    }

    companion object {
        private const val COLLECTION = "prices"
        private val DEFAULT_IMAGE =
            "mongo:8.2@sha256:e0ce8c35124d4a9f9785532d1f268f39e9728ffa1cb38f46fa482436424c4bd3"

        private lateinit var container: MongoDBContainer
        private lateinit var client: MongoClient

        @JvmStatic
        @BeforeAll
        fun startContainer() {
            val image = System.getProperty("arc.mongo.replicaset.image", DEFAULT_IMAGE)
            require("@sha256:" in image) { "The MongoDB image must be pinned by digest ('$image' does not contain '@sha256:')." }
            try {
                container = MongoDBContainer(DockerImageName.parse(image).asCompatibleSubstituteFor("mongo")).withReplicaSet()
                container.start()
                val initiated = container.execInContainer(
                    "mongosh",
                    "--quiet",
                    "--eval",
                    "try { if (rs.status().myState !== 1) { rs.initiate() } } catch (e) { rs.initiate() } " +
                        "for (let i = 0; i < 60; i++) { if (db.hello().isWritablePrimary) { quit(0) } sleep(500) } quit(1)"
                )
                check(initiated.exitCode == 0) { "Could not bring the MongoDB replica set to primary: ${initiated.stderr}" }
            } catch (throwable: Throwable) {
                if (::container.isInitialized) runCatching { container.stop() }
                throw IllegalStateException("mongoReplicaSetTest requires Docker and the pinned MongoDB image '$image'.", throwable)
            }
            client = MongoClients.create(
                MongoClientSettings.builder()
                    .applyConnectionString(ConnectionString(container.connectionString))
                    .uuidRepresentation(UuidRepresentation.STANDARD)
                    .build()
            )
        }

        @JvmStatic
        @AfterAll
        fun stopContainer() {
            if (::client.isInitialized) client.close()
            if (::container.isInitialized) container.stop()
        }
    }
}
