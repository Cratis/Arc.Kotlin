// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.commands.CommandContext
import io.cratis.arc.commands.CommandHandler
import io.cratis.arc.metadata.CommandDescriptor
import io.cratis.arc.rehearsals.RehearsalContext
import io.cratis.arc.rehearsals.RehearsalDefinition
import io.cratis.arc.rehearsals.RehearsalTrust
import io.cratis.arc.rehearsals.rehearsal
import io.cratis.arc.switching.AvailabilityOverridePermission
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AvailabilityLayersTest {
    private val memory = InMemoryAvailability()
    private val caller = ArcPrincipal("Ada", true)

    private data class DockVessel(val vesselId: String = "v1")
    private data class PayInvoice(val invoiceId: String = "i1")

    private class Handler(type: Class<*>, location: List<String>) : CommandHandler {
        override val commandType: Class<*> = type
        override val metadata = CommandDescriptor(type.simpleName, type.name, location = location)
        override val allowsAnonymous: Boolean = false
        override suspend fun invoke(context: CommandContext): Any? = null
    }

    private val service = AvailabilityService(
        AvailabilityOptions(
            AvailabilityDefinition(parts = mapOf(DockVessel::class.java.name to listOf(AvailabilityExpression.availableFor("Plus")))),
            memory,
            memory
        ),
        listOf(
            Handler(DockVessel::class.java, listOf("io", "cratis", "Fleet", "Vessels", "Docking")),
            Handler(PayInvoice::class.java, listOf("io", "cratis", "Fleet", "Billing", "Invoicing"))
        ),
        emptyList(),
        segmentsToSkip = 2
    )
    private val dock = service.partOfCommand(DockVessel::class.java.name)!!
    private val pay = service.partOfCommand(PayInvoice::class.java.name)!!

    private fun decide(part: AvailabilityPart, context: RehearsalContext): AvailabilityDecision =
        runBlocking { service.decide(AvailabilityCaller("acme", caller, emptyMap(), context), part) }

    private fun inRehearsal(definition: RehearsalDefinition, overrides: String? = null, permission: AvailabilityOverridePermission = AvailabilityOverridePermission.None) =
        RehearsalContext(definition, overrides, permission, RehearsalTrust.Policy)

    private fun overrides(vararg switches: Pair<String, AvailabilitySwitch>) = AvailabilityOverrideEncoding.encode(service.overrideManifest, switches.toMap())

    @Test
    fun `the override entries are the declared audiences and every module, feature and slice path`() {
        assertEquals(
            listOf(
                "audience:Plus",
                "part:Fleet", "part:Fleet/Billing", "part:Fleet/Billing/Invoicing", "part:Fleet/Vessels", "part:Fleet/Vessels/Docking"
            ),
            service.overrideManifest.entries
        )
    }

    @Test
    fun `the rehearsal preset grants the audiences the application declares`() {
        assertFalse(decide(dock, RehearsalContext.PRODUCTION).isAvailable)
        assertTrue(decide(dock, inRehearsal(rehearsal("Staging") { grants("Plus") })).isAvailable)
        assertFalse(decide(dock, inRehearsal(rehearsal("Staging") { grants("Undeclared") })).isAvailable)
    }

    @Test
    fun `an audience source can grant to one rehearsal`() {
        memory.grantToRehearsal("staging", "Plus")
        try {
            assertTrue(decide(dock, inRehearsal(rehearsal("Staging"))).isAvailable)
            assertFalse(decide(dock, RehearsalContext.PRODUCTION).isAvailable)
        } finally {
            memory.withdrawFromRehearsal("staging", "Plus")
        }
    }

    @Test
    fun `the rehearsal preset suspends a path and everything beneath it, and no override opens it`() {
        val staging = rehearsal("Staging") { suspends("Fleet/Billing") }
        val opened = overrides("part:Fleet/Billing" to AvailabilitySwitch.On)
        val decision = decide(pay, inRehearsal(staging, opened, AvailabilityOverridePermission.Widen))
        assertFalse(decision.isAvailable)
        assertTrue(decision.isSuspended)
        assertTrue(decide(dock, inRehearsal(staging)).let { !it.isSuspended })
    }

    @Test
    fun `a real suspension is never overridable`() {
        memory.suspend("Fleet/Billing")
        try {
            val opened = overrides("part:Fleet" to AvailabilitySwitch.On)
            assertTrue(decide(pay, RehearsalContext(null, opened, AvailabilityOverridePermission.Widen, RehearsalTrust.Development)).isSuspended)
        } finally {
            memory.resume("Fleet/Billing")
        }
    }

    @Test
    fun `a widening caller switches parts and audiences on, and off wins over on`() {
        val widen = { text: String -> RehearsalContext(null, text, AvailabilityOverridePermission.Widen, RehearsalTrust.Development) }
        assertTrue(decide(dock, widen(overrides("part:Fleet/Vessels" to AvailabilitySwitch.On))).isAvailable)
        assertTrue(decide(dock, widen(overrides("audience:Plus" to AvailabilitySwitch.On))).isAvailable)
        assertFalse(decide(pay, widen(overrides("part:Fleet" to AvailabilitySwitch.Off))).isAvailable)
        assertFalse(decide(dock, widen(overrides("part:Fleet" to AvailabilitySwitch.On, "part:Fleet/Vessels/Docking" to AvailabilitySwitch.Off))).isAvailable)
    }

    @Test
    fun `a narrowing caller can only switch off`() {
        val narrow = { text: String -> RehearsalContext(null, text, AvailabilityOverridePermission.Narrow, RehearsalTrust.Policy) }
        assertFalse(decide(dock, narrow(overrides("part:Fleet/Vessels" to AvailabilitySwitch.On))).isAvailable)
        assertFalse(decide(pay, narrow(overrides("part:Fleet/Billing" to AvailabilitySwitch.Off))).isAvailable)
        val granted = inRehearsal(rehearsal("Staging") { grants("Plus") }, overrides("audience:Plus" to AvailabilitySwitch.Off), AvailabilityOverridePermission.Narrow)
        assertFalse(decide(dock, granted).isAvailable)
    }

    @Test
    fun `overrides encoded against another manifest are dropped and change nothing`() {
        val stale = RehearsalContext(null, "v1.0000000000000000.AQ", AvailabilityOverridePermission.Widen, RehearsalTrust.Development)
        assertFalse(decide(dock, stale).isAvailable)
        assertTrue(decide(pay, stale).isAvailable)
    }

    @Test
    fun `the model reports the audiences, the entries, their version and the applicable overrides`() {
        val text = overrides("audience:Plus" to AvailabilitySwitch.On, "part:Fleet/Billing" to AvailabilitySwitch.Off)
        val model = service.model(RehearsalContext(null, text, AvailabilityOverridePermission.Narrow, RehearsalTrust.Policy))
        assertEquals(listOf("Plus"), model.audiences.map(AvailabilityAudienceModel::name))
        assertEquals(service.overrideManifest.version, model.manifestVersion)
        assertEquals(service.overrideManifest.entries, model.entries)
        assertEquals(AvailabilityOverrides(disabledPaths = listOf("Fleet/Billing")), model.overrides)
    }
}
