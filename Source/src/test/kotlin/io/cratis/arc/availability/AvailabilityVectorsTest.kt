// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import tools.jackson.databind.json.JsonMapper

/** Runs the vectors every Arc implementation shares against the manifest decision of this one. */
class AvailabilityVectorsTest {
    private val mapper = JsonMapper.builder().build()
    private val document = mapper.readTree(javaClass.getResourceAsStream("gates.json")!!.use { it.readBytes().decodeToString() })

    @TestFactory
    fun `the shared vectors decide the same everywhere`(): List<DynamicTest> {
        assertEquals("cratis-availability-vectors", document.path("format").asString())
        val manifest = AvailabilityManifest.decode(document.path("manifest"))
        val cases = document.path("cases").iterator().asSequence().toList()
        assertTrue(cases.isNotEmpty())
        return cases.map { case ->
            DynamicTest.dynamicTest(case.path("name").asString()) {
                val context = case.path("context")
                val decision = runBlocking {
                    manifest.decide(
                        case.path("part").asString(),
                        AvailabilityManifestContext(
                            tenant = context.path("tenant").takeIf { it.isString }?.asString(),
                            user = context.path("user").takeIf { it.isString }?.asString(),
                            audiences = context.path("audiences").iterator().asSequence().map { it.asString() }.toList(),
                            suspended = context.path("suspended").iterator().asSequence().map { it.asString() }.toList(),
                            values = AvailabilityManifest.plainObject(context.path("values")),
                            arguments = case.path("arguments").takeIf { !it.isMissingNode }?.let(AvailabilityManifest::plain)
                        )
                    )
                }
                val expected = case.path("expect")
                assertEquals(expected.path("available").asBoolean(), decision.available)
                if (!decision.available) assertEquals(expected.path("reason").asString(), decision.reason)
            }
        }
    }

    @Test
    fun `a document that is not a version 1 manifest is refused`() {
        assertThrows(AvailabilityManifestException::class.java) {
            AvailabilityManifest.decode("{\"format\": \"cratis-availability-manifest\", \"version\": 2}")
        }
        assertThrows(AvailabilityManifestException::class.java) {
            AvailabilityManifest.decode("not json")
        }
    }
}
