// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class RehearsalsTest {
    @ParameterizedTest
    @ValueSource(strings = ["Staging", "a", "Partner-Sandbox-2", "A2345678901234567890123456789012"])
    fun `a name that starts with a letter and holds letters, digits and dashes is valid`(name: String) {
        assertTrue(RehearsalName.isValid(name))
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "2fast", "-staging", "with space", "under_score", "A23456789012345678901234567890123", "Production", "production", "MAIN", "main"])
    fun `a malformed or reserved name is not valid and cannot be created`(name: String) {
        assertFalse(RehearsalName.isValid(name))
        assertThrows(InvalidRehearsalName::class.java) { RehearsalName(name) }
    }

    @Test
    fun `a name is matched without regard to case and is lowercased in physical names`() {
        val name = RehearsalName("Staging")
        assertTrue(name.matches("STAGING"))
        assertEquals(RehearsalName("staging"), name)
        assertEquals("staging", name.physicalName)
        assertEquals("Staging", name.value())
    }

    @Test
    fun `the builder trims, de-duplicates and keeps the order of grants and suspensions`() {
        val staging = rehearsal("Staging") {
            description("Against partners' test systems")
            grants(" Preview ", "Plus", "Preview", " ")
            suspends("/Payments/Settlement/", "Payments/Settlement", "Fleet")
            chronicle { it.allowMerge() }
        }
        assertEquals("Against partners' test systems", staging.description)
        assertEquals(listOf("Preview", "Plus"), staging.grants)
        assertEquals(listOf("Payments/Settlement", "Fleet"), staging.suspends)
        assertTrue(staging.chronicle.allowMerge)
        assertFalse(rehearsal("Demo").chronicle.allowMerge)
    }

    @Test
    fun `rehearsals are found without regard to case and listed by name`() {
        val staging = rehearsal("Staging")
        val demo = rehearsal("Demo")
        val rehearsals = Rehearsals.of(staging, demo)
        assertSame(staging, rehearsals.find("staging"))
        assertNull(rehearsals.find("Unknown"))
        assertNull(rehearsals.find(null))
        assertEquals(listOf("Demo", "Staging"), rehearsals.all.map { it.name.value() })
        assertTrue(Rehearsals.NONE.isEmpty)
    }

    @Test
    fun `two rehearsals with the same name without regard to case fail`() {
        val error = assertThrows(DuplicateRehearsal::class.java) { Rehearsals.of(rehearsal("Staging"), rehearsal("STAGING")) }
        assertTrue(error.message!!.contains("STAGING"), error.message)
    }
}
