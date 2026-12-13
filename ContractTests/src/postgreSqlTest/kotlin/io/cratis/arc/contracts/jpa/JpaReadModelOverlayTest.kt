// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.contracts.jpa

import io.cratis.arc.rehearsals.RehearsalName
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlay
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlays
import io.cratis.arc.springdata.jpa.overlays.ChronicleJpaReadModelTombstones
import io.cratis.arc.springdata.jpa.overlays.ReadModelOverlayStatementInspector
import jakarta.persistence.Column
import jakarta.persistence.Embeddable
import jakarta.persistence.EmbeddedId
import jakarta.persistence.Entity
import jakarta.persistence.EntityManagerFactory
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.io.Serializable
import java.sql.DriverManager
import java.time.Duration
import java.util.UUID
import java.util.function.Supplier
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.utility.DockerImageName

/**
 * Real-server proof that Hibernate queries in a rehearsal or branch read the rehearsal's or branch's rows on top of
 * production's in PostgreSQL, through the derived tables [ReadModelOverlayStatementInspector] puts in place of the
 * production tables, with the instances Chronicle's tombstones record as removed hidden, composite keys matched on
 * Chronicle's canonical encoding and a branch of production read at its fork point.
 *
 * The tables and tombstones are laid out the way Chronicle lays them out: `{table}~{suffix}` next to production's, and
 * `BranchTombstones` (or `BranchTombstones~{branch}`) in the event store database of the layer,
 * `{database}+es+{event store}+{namespace}` followed by `~{rehearsal}` for a rehearsal.
 */
class JpaReadModelOverlayTest {
    @Entity
    @Table(name = "prices")
    data class Price(@Id var id: String = "", var product: String = "", var amount: Int = 0)

    @Embeddable
    data class StockKey(var region: String = "", var sku: String = "") : Serializable

    @Entity
    @Table(name = "stock")
    data class Stock(@EmbeddedId var key: StockKey = StockKey(), @Column(name = "on_hand") var onHand: Int = 0)

    @Entity
    @Table(name = "accounts")
    data class Account(@Id var id: UUID = UUID(0, 0), var name: String = "")

    interface Prices : JpaRepository<Price, String> {
        fun findByProduct(product: String): List<Price>
        fun findByAmountGreaterThan(amount: Int, pageable: org.springframework.data.domain.Pageable): org.springframework.data.domain.Page<Price>
    }

    interface Stocks : JpaRepository<Stock, StockKey>

    interface Accounts : JpaRepository<Account, UUID>

    private val staging = RehearsalName("Staging")

    @Test
    fun `production reads production only`() {
        assertEquals(listOf("a", "b", "c", "late"), prices().findAll(Sort.by("id")).map { it.id })
    }

    @Test
    fun `a rehearsal reads its own rows over production and hides what it removed`() {
        ReadModelOverlays.enter(ReadModelOverlay.forRehearsal(staging)).use {
            val prices = prices()
            assertEquals(
                listOf(Price("a", "milk", 10), Price("b", "rehearsed", 25), Price("d", "new", 40), LATE),
                prices.findAll(Sort.by("id"))
            )
            assertEquals(4, prices.count())
            assertFalse(prices.existsById("c"))
            assertEquals(listOf(Price("b", "rehearsed", 25)), prices.findByProduct("rehearsed"))
            assertTrue(prices.findByProduct("bread").isEmpty(), "A row the rehearsal changed was filtered on production's version.")
            val page = prices.findByAmountGreaterThan(15, PageRequest.of(0, 1, Sort.by("amount")))
            assertEquals(2, page.totalElements)
            assertEquals(listOf(Price("b", "rehearsed", 25)), page.content)
        }
    }

    @Test
    fun `writes in a rehearsal go to production's table`() {
        ReadModelOverlays.enter(ReadModelOverlay.forRehearsal(staging)).use {
            inTransaction { it.persist(Price("written", "by-rehearsal", 1)) }
        }
        assertEquals(1, count("SELECT count(*) FROM prices WHERE id = 'written'"))
        assertEquals(0, count("SELECT count(*) FROM \"prices~staging\" WHERE id = 'written'"))
        inTransaction { it.remove(it.find(Price::class.java, "written")) }
    }

    @Test
    fun `a branch of production reads production at its fork point with its own removals`() {
        ReadModelOverlays.enter(ReadModelOverlay.forBranch("a", null, 10)).use {
            assertEquals(listOf(Price("a", "branched", 11), Price("c", "eggs", 30)), prices().findAll(Sort.by("id")))
        }
    }

    @Test
    fun `a branch of a rehearsal reads the branch over the live rehearsal over production`() {
        ReadModelOverlays.enter(ReadModelOverlay.forBranch("simulation-1", staging)).use {
            assertEquals(
                listOf(Price("a", "milk", 10), Price("b", "rehearsed", 25), Price("d", "branched", 41), LATE),
                prices().findAll(Sort.by("id"))
            )
        }
    }

    @Test
    fun `instances with composite keys are matched on Chronicle's canonical encoding`() {
        ReadModelOverlays.enter(ReadModelOverlay.forRehearsal(staging)).use {
            assertEquals(
                listOf(Stock(StockKey("north", "milk"), 7), Stock(StockKey("south", "milk"), 3)),
                stocks().findAll().sortedBy { it.key.region }
            )
        }
    }

    @Test
    fun `uuid keys are matched on their canonical form`() {
        ReadModelOverlays.enter(ReadModelOverlay.forRehearsal(staging)).use {
            assertEquals(listOf("kept"), accounts().findAll().map { it.name })
        }
    }

    // A fresh entity manager for every repository, so no instance read in one context is served from the cache in another.
    private fun prices(): Prices = repositories().getRepository(Prices::class.java)

    private fun stocks(): Stocks = repositories().getRepository(Stocks::class.java)

    private fun accounts(): Accounts = repositories().getRepository(Accounts::class.java)

    private fun repositories() = JpaRepositoryFactory(entityManagerFactory.createEntityManager())

    private fun inTransaction(work: (jakarta.persistence.EntityManager) -> Unit) {
        val entityManager = entityManagerFactory.createEntityManager()
        try {
            entityManager.transaction.begin()
            work(entityManager)
            entityManager.transaction.commit()
        } finally {
            entityManager.close()
        }
    }

    companion object {
        private const val DEFAULT_IMAGE =
            "postgres:16-alpine@sha256:38fc304aa5b136f221507ef048367b45c83eb46f171b72bb944de128966a79d6"
        private const val DATABASE = "readmodels"
        private const val CHRONICLE_DATABASE = "chronicle"
        private const val EVENT_STORE = "Shop"
        private const val PASSWORD = "arc-test-only"
        // Production changed this row after the fork point of the branch of production the tests read.
        private val LATE = Price("late", "after-fork", 5)
        private val REMOVED_ACCOUNT = UUID.fromString("6b1c2e1f-0a64-4f37-9d6e-2b0d2f4c9a10")

        private lateinit var container: GenericContainer<*>
        private lateinit var serverUrl: String
        private lateinit var entityManagerFactory: EntityManagerFactory

        @JvmStatic
        @BeforeAll
        fun start() {
            val image = System.getProperty("arc.postgresql.image", DEFAULT_IMAGE)
            require("@sha256:" in image) { "The PostgreSQL image must be pinned by digest ('$image' does not contain '@sha256:')." }
            try {
                container = GenericContainer(DockerImageName.parse(image))
                    .withEnv("POSTGRES_PASSWORD", PASSWORD)
                    .withEnv("POSTGRES_DB", DATABASE)
                    .withExposedPorts(5432)
                    .waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*\\n", 2))
                    .withStartupTimeout(Duration.ofMinutes(2))
                container.start()
            } catch (throwable: Throwable) {
                if (::container.isInitialized) runCatching { container.stop() }
                throw IllegalStateException("postgreSqlTest requires Docker and the pinned PostgreSQL image '$image'.", throwable)
            }
            serverUrl = "jdbc:postgresql://${container.host}:${container.getMappedPort(5432)}"
            seed()

            val dataSource = DriverManagerDataSource("$serverUrl/$DATABASE", "postgres", PASSWORD)
            val tombstones = ChronicleJpaReadModelTombstones.postgreSql(
                serverUrl,
                CHRONICLE_DATABASE,
                EVENT_STORE,
                "postgres",
                PASSWORD,
                Supplier { "Default" }
            )
            val factory = LocalContainerEntityManagerFactoryBean()
            factory.dataSource = dataSource
            factory.jpaVendorAdapter = HibernateJpaVendorAdapter()
            factory.setManagedTypes(
                org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes.of(
                    Price::class.java.name,
                    Stock::class.java.name,
                    Account::class.java.name
                )
            )
            factory.setJpaPropertyMap(
                mapOf(
                    "hibernate.hbm2ddl.auto" to "none",
                    "hibernate.session_factory.statement_inspector" to ReadModelOverlayStatementInspector(dataSource, tombstones)
                )
            )
            factory.afterPropertiesSet()
            entityManagerFactory = factory.getObject()!!
        }

        @JvmStatic
        @AfterAll
        fun stop() {
            if (::entityManagerFactory.isInitialized) entityManagerFactory.close()
            if (::container.isInitialized) container.stop()
        }

        private fun seed() {
            execute(
                DATABASE,
                """
                CREATE TABLE prices (id varchar PRIMARY KEY, product varchar NOT NULL, amount int NOT NULL, "__lastHandledEventSequenceNumber" bigint);
                INSERT INTO prices VALUES ('a', 'milk', 10, 1), ('b', 'bread', 20, 2), ('c', 'eggs', 30, 3), ('late', 'after-fork', 5, 20);
                CREATE TABLE "prices~staging" (id varchar PRIMARY KEY, product varchar NOT NULL, amount int NOT NULL, "__lastHandledEventSequenceNumber" bigint);
                INSERT INTO "prices~staging" VALUES ('b', 'rehearsed', 25, 4), ('d', 'new', 40, 5);
                CREATE TABLE "prices~zklycewkdo" (id varchar PRIMARY KEY, product varchar NOT NULL, amount int NOT NULL, "__lastHandledEventSequenceNumber" bigint);
                INSERT INTO "prices~zklycewkdo" VALUES ('a', 'branched', 11, 11);
                CREATE TABLE "prices~staging~hrjj3msa7y" (id varchar PRIMARY KEY, product varchar NOT NULL, amount int NOT NULL, "__lastHandledEventSequenceNumber" bigint);
                INSERT INTO "prices~staging~hrjj3msa7y" VALUES ('d', 'branched', 41, 6);

                CREATE TABLE stock (region varchar, sku varchar, on_hand int NOT NULL, "__compositeKey" varchar, PRIMARY KEY (region, sku));
                INSERT INTO stock VALUES ('north', 'milk', 5, '~k1:north|milk'), ('south', 'milk', 3, '~k1:south|milk'), ('west', 'milk', 9, '~k1:west|milk');
                CREATE TABLE "stock~staging" (region varchar, sku varchar, on_hand int NOT NULL, "__compositeKey" varchar, PRIMARY KEY (region, sku));
                INSERT INTO "stock~staging" VALUES ('north', 'milk', 7, '~k1:north|milk');

                CREATE TABLE accounts (id uuid PRIMARY KEY, name varchar NOT NULL);
                INSERT INTO accounts VALUES ('$REMOVED_ACCOUNT', 'removed'), ('${UUID.randomUUID()}', 'kept');
                """
            )
            execute(DATABASE, "CREATE DATABASE \"$CHRONICLE_DATABASE+es+$EVENT_STORE+Default\"")
            execute(DATABASE, "CREATE DATABASE \"$CHRONICLE_DATABASE+es+$EVENT_STORE+Default~staging\"")
            val tombstones = """("Suffix" varchar NOT NULL, "Container" varchar NOT NULL, "Key" varchar NOT NULL)"""
            execute(
                "$CHRONICLE_DATABASE+es+$EVENT_STORE+Default~staging",
                """
                CREATE TABLE "BranchTombstones" $tombstones;
                INSERT INTO "BranchTombstones" VALUES ('staging', 'prices', 'c'), ('staging', 'stock', '~k1:west|milk'),
                    ('staging', 'accounts', '$REMOVED_ACCOUNT'), ('staging', 'other', 'a');
                CREATE TABLE "BranchTombstones~hrjj3msa7y" $tombstones;
                INSERT INTO "BranchTombstones~hrjj3msa7y" VALUES ('staging~hrjj3msa7y', 'prices', 'zzz');
                """
            )
            execute(
                "$CHRONICLE_DATABASE+es+$EVENT_STORE+Default",
                """
                CREATE TABLE "BranchTombstones~zklycewkdo" $tombstones;
                INSERT INTO "BranchTombstones~zklycewkdo" VALUES ('zklycewkdo', 'prices', 'b');
                """
            )
        }

        private fun execute(database: String, sql: String) {
            DriverManager.getConnection("$serverUrl/${database.replace("+", "%2B")}", "postgres", PASSWORD).use { connection ->
                connection.createStatement().use { it.execute(sql) }
            }
        }

        private fun count(sql: String): Int =
            DriverManager.getConnection("$serverUrl/$DATABASE", "postgres", PASSWORD).use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery(sql).use { result -> result.next(); result.getInt(1) }
                }
            }
    }
}
