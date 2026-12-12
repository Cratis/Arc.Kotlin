// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

import io.cratis.arc.switching.AvailabilityOverridePermission
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.api.Test

class AvailabilityOverrideEncodingTest {
    // The published vector of the shared contract.
    private val manifest = AvailabilityOverrideManifest.from(listOf("Preview", "Plus"), listOf("Fleet/Billing", "Fleet"))

    @Test
    fun `the entries are the audiences then the part paths, each sorted ordinal, and the version is the published one`() {
        assertEquals(listOf("audience:Plus", "audience:Preview", "part:Fleet", "part:Fleet/Billing"), manifest.entries)
        assertEquals("69cd5d8b63aa83f5", manifest.version)
    }

    @Test
    fun `switching Plus on and Fleet Billing off encodes to the published value`() {
        val encoded = AvailabilityOverrideEncoding.encode(
            manifest,
            mapOf("audience:Plus" to AvailabilitySwitch.On, "part:Fleet/Billing" to AvailabilitySwitch.Off, "part:Unknown" to AvailabilitySwitch.On)
        )
        assertEquals("v1.69cd5d8b63aa83f5.gQ", encoded)
    }

    @Test
    fun `the published value decodes to what it switches`() {
        val decoding = AvailabilityOverrideEncoding.decode("v1.69cd5d8b63aa83f5.gQ", manifest)
        assertTrue(decoding.isDecoded)
        assertEquals(AvailabilityOverrides(enabledAudiences = listOf("Plus"), disabledPaths = listOf("Fleet/Billing")), decoding.overrides)
    }

    @Test
    fun `nothing switched leaves out every byte`() {
        assertEquals("v1.69cd5d8b63aa83f5.", AvailabilityOverrideEncoding.encode(manifest, emptyMap()))
        assertTrue(AvailabilityOverrideEncoding.decode("v1.69cd5d8b63aa83f5.", manifest).overrides!!.isEmpty)
    }

    @ParameterizedTest
    @CsvSource(
        "v2.69cd5d8b63aa83f5.gQ, UnsupportedEncoding",
        "v1.0000000000000000.gQ, ManifestVersionMismatch",
        "v1.69cd5d8b63aa83f5.Aw, UnassignedSwitchValue",
        "v1.69cd5d8b63aa83f5.gQE, Malformed",
        "v1.69cd5d8b63aa83f5.gR, Malformed",
        "v1.69cd5d8b63aa83f5.g+, Malformed",
        "v1.69CD5D8B63AA83F5.gQ, Malformed",
        "v1.69cd5d8b63aa83f5, Malformed",
        "'', Malformed"
    )
    fun `what cannot be decoded is refused with the reason`(text: String, expected: OverrideDecodeFailure) {
        val decoding = AvailabilityOverrideEncoding.decode(text, manifest)
        assertFalse(decoding.isDecoded)
        assertEquals(expected, decoding.failure)
    }

    @Test
    fun `narrow keeps only what is switched off, and none keeps nothing`() {
        val overrides = AvailabilityOverrides(listOf("Plus"), listOf("Trial"), listOf("Fleet"), listOf("Fleet/Billing"))
        assertEquals(overrides, overrides.permittedBy(AvailabilityOverridePermission.Widen))
        assertEquals(
            AvailabilityOverrides(disabledAudiences = listOf("Trial"), disabledPaths = listOf("Fleet/Billing")),
            overrides.permittedBy(AvailabilityOverridePermission.Narrow)
        )
        assertTrue(overrides.permittedBy(AvailabilityOverridePermission.None).isEmpty)
    }
}
