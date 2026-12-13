// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springdata.mongodb

import com.mongodb.client.MongoDatabase
import io.cratis.arc.rehearsals.RehearsalName
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlay
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlayLayer
import io.cratis.arc.springdata.mongodb.overlays.ChronicleMongoReadModelTombstones
import io.cratis.arc.springdata.mongodb.overlays.MongoOverlayPipeline
import io.cratis.arc.springdata.mongodb.overlays.MongoReadModelOverlays
import io.cratis.arc.springdata.mongodb.overlays.MongoReadModelTombstones
import io.cratis.arc.springdata.mongodb.springboot.ArcSpringDataMongoAutoConfiguration
import java.util.UUID
import org.bson.BsonBinary
import org.bson.BsonInt64
import org.bson.BsonString
import org.bson.UuidRepresentation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.data.mongodb.MongoDatabaseFactory

class MongoReadModelOverlayTests {
    private val runner = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(ArcSpringDataMongoAutoConfiguration::class.java))
        .withBean(MongoDatabaseFactory::class.java, { mock(MongoDatabaseFactory::class.java) })

    @Test
    fun `every MongoDB database factory reads through read model overlays`() {
        runner.run { context ->
            assertEquals(null, context.startupFailure)
            assertTrue(MongoReadModelOverlays.isWrapped(context.getBean(MongoDatabaseFactory::class.java)))
            assertTrue(context.getBean(MongoReadModelTombstones::class.java) is ChronicleMongoReadModelTombstones)
        }
    }

    @Test
    fun `an application replaces the overlays and the tombstones`() {
        val tombstones = mock(MongoReadModelTombstones::class.java)
        runner
            .withBean("arcMongoReadModelOverlays", BeanPostProcessor::class.java, { object : BeanPostProcessor {} })
            .withBean(MongoReadModelTombstones::class.java, { tombstones })
            .run { context ->
                assertFalse(MongoReadModelOverlays.isWrapped(context.getBean(MongoDatabaseFactory::class.java)))
                assertSame(tombstones, context.getBean(MongoReadModelTombstones::class.java))
            }
    }

    @Test
    fun `tombstones are located in the event store database of the layer`() {
        val tombstones = ChronicleMongoReadModelTombstones()
        val shop = database("Shop")
        val tenant = database("Shop+tenant-a")
        val staging = ReadModelOverlayLayer.forRehearsal(RehearsalName("Staging"))
        val branch = ReadModelOverlayLayer.forBranch("zklycewkdo", null)
        val branchOfStaging = ReadModelOverlayLayer.forBranch("zklycewkdo", RehearsalName("Staging"))

        assertEquals("Shop+es+Default~staging.branch-tombstones", tombstones.location(shop, staging).fullName)
        assertEquals("Shop+es+tenant-a~staging.branch-tombstones", tombstones.location(tenant, staging).fullName)
        assertEquals("Shop+es+Default.branch-tombstones~zklycewkdo", tombstones.location(shop, branch).fullName)
        assertEquals("Shop+es+Default~staging.branch-tombstones~zklycewkdo", tombstones.location(shop, branchOfStaging).fullName)
        assertEquals("Store+es+tenant-a~staging.branch-tombstones", ChronicleMongoReadModelTombstones("Store").location(tenant, staging).fullName)
    }

    @Test
    fun `removed keys match every representation an identifier can have`() {
        val id = UUID.randomUUID()
        val ids = MongoOverlayPipeline.idsFor(listOf(id.toString(), "42", "name"))

        assertTrue(BsonBinary(id, UuidRepresentation.STANDARD) in ids)
        assertTrue(BsonBinary(id, UuidRepresentation.JAVA_LEGACY) in ids)
        assertTrue(BsonString(id.toString()) in ids)
        assertTrue(BsonInt64(42) in ids)
        assertTrue(BsonString("name") in ids)
    }

    @Test
    fun `a branch of production unions its collection over production read at the fork point`() {
        val stages = MongoOverlayPipeline.stages("prices", ReadModelOverlay.forBranch("a", null, 7), listOf(listOf(BsonString("b"))))

        assertEquals("{\"_id\": {\"\$nin\": [\"b\"]}}", stages[0]["\$match"]!!.asDocument().toJson())
        assertTrue(stages[1]["\$match"]!!.asDocument().toJson().contains("\"\$lte\": 7"))
        assertEquals("prices~zklycewkdo", stages[3]["\$unionWith"]!!.asDocument()["coll"]!!.asString().value)
    }

    private fun database(name: String): MongoDatabase = mock(MongoDatabase::class.java).also { `when`(it.name).thenReturn(name) }
}
