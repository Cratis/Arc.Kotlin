// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.
@file:Suppress("DEPRECATION")

package io.cratis.arc.rehearsals

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.availability.AvailabilityOptions
import io.cratis.arc.availability.AvailabilityService
import io.cratis.arc.availability.InMemoryAvailability
import io.cratis.arc.switching.AvailabilityOverridePermission
import io.cratis.arc.switching.DefaultSwitchingPolicy
import io.cratis.arc.switching.SwitchingDiscovery
import io.cratis.arc.switching.SwitchingOptions
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/** The deprecated `rehearsalRoles`: after the lock and the rehearsal's gates, outside Development, a caller must hold one. */
class RehearsalRolesTest {
    private val rehearsals = Rehearsals.of(
        rehearsal("Staging") {
            availableFor("Rehearsers")
            allowsOverrides(AvailabilityOverridePermission.Narrow) { it.availableFor("Rehearsers") }
        },
        rehearsal("Closed") { availableFor("Nobody") }
    )
    private val grants = InMemoryAvailability().also { it.grantToUser("ada", "Rehearsers") }
    private val availability = AvailabilityService(AvailabilityOptions(audienceSource = grants), emptyList(), emptyList())

    // ada passes Staging's gates and holds the Tester role; bob passes no gate.
    private val tester = ArcPrincipal("ada", true, setOf("Tester"))
    private val stranger = ArcPrincipal("bob", true)

    private fun options(vararg roles: String, allowRehearsalSwitching: Boolean = true) =
        SwitchingOptions(allowRehearsalSwitching = allowRehearsalSwitching, rehearsalRoles = roles.toList())

    private fun policy(isDevelopment: Boolean) = DefaultSwitchingPolicy(availability, null, isDevelopment)

    private fun resolve(
        options: SwitchingOptions,
        principal: ArcPrincipal = tester,
        rehearsal: String = "Staging",
        isDevelopment: Boolean = false,
        proof: ForwardedRehearsalProof? = null
    ): RehearsalResolution = runBlocking {
        RehearsalResolver(rehearsals, policy(isDevelopment), options, isDevelopment, proof != null)
            .resolve(RehearsalRequest(principal, mapOf(RehearsalHeaders.REHEARSAL to listOf(rehearsal)), proof))
    }

    private fun selection(options: SwitchingOptions, isDevelopment: Boolean = false) =
        RehearsalSelection(rehearsals, policy(isDevelopment), options, isDevelopment)

    private fun refusalOf(options: SwitchingOptions, principal: ArcPrincipal = tester, rehearsal: String = "Staging", isDevelopment: Boolean = false) =
        runBlocking { selection(options, isDevelopment).refusalFor(principal, null, rehearsals.find(rehearsal)!!) }

    @Test
    fun `a caller holding one of the roles that passes the gates is accepted`() {
        assertEquals("Staging", resolve(options("Developer", " Tester ")).context?.rehearsal?.name?.value())
        assertNull(refusalOf(options("Developer", " Tester ")))
    }

    @Test
    fun `a caller that passes the gates holding none of the roles is refused as not permitted`() = runBlocking {
        assertEquals(RehearsalRefusal.NotPermitted, resolve(options("Developer")).refusal)
        assertEquals(RehearsalRefusal.NotPermitted, refusalOf(options("Developer")))
        assertEquals(SelectableRehearsals(emptyList(), "none", "forbidden"), selection(options("Developer")).selectableFor(tester, null, "Staging"))
    }

    @ParameterizedTest
    @CsvSource("Tester,true", "Developer,false", "'',false")
    @Suppress("DEPRECATION")
    fun `the roles a host resolved apart from the principal decide in place of the principal's roles`(held: String, accepted: Boolean) =
        runBlocking {
            // The principal's own roles would give the opposite decision from the host's evidence.
            val principal = if (accepted) ArcPrincipal("ada", true) else tester
            val evidence = RehearsalRoleEvidence(principal, listOf(held).filter(String::isNotEmpty))
            withContext(evidence) {
                val roles = options("Tester")
                val resolved = RehearsalResolver(rehearsals, policy(false), roles, false)
                    .resolve(RehearsalRequest(principal, mapOf(RehearsalHeaders.REHEARSAL to listOf("Staging"))))
                val refusal = if (accepted) null else RehearsalRefusal.NotPermitted
                assertEquals(refusal, resolved.refusal)
                assertEquals(refusal, selection(roles).refusalFor(principal, null, rehearsals.find("Staging")!!))
            }
        }

    @Test
    fun `rehearsal role evidence applies only to the principal it was captured for`() = runBlocking {
        // Both instances pass the rehearsal's gates and share an identity identifier, but neither carries the role.
        val caller = ArcPrincipal("ada", true)
        val other = ArcPrincipal("ada", true)
        val developerOnly = selection(options("Developer"))
        val staging = rehearsals.find("Staging")!!
        withContext(RehearsalRoleEvidence(caller, listOf("Developer"))) {
            assertNull(developerOnly.refusalFor(caller, null, staging))
            assertEquals(RehearsalRefusal.NotPermitted, developerOnly.refusalFor(other, null, staging))
            assertNull(selection(options("Tester")).refusalFor(tester, null, staging))
        }
    }

    @Test
    fun `unbound rehearsal role evidence cannot grant selection`() = runBlocking {
        val staging = rehearsals.find("Staging")!!
        val selection = selection(options("Tester"))
        withContext(RehearsalRoleEvidence(listOf("Tester"))) {
            assertEquals(RehearsalRefusal.NotPermitted, selection.refusalFor(ArcPrincipal("ada", true), null, staging))
        }
    }

    @Test
    fun `a list entry holding a comma is one role`() {
        assertEquals(RehearsalRefusal.NotPermitted, resolve(options("Developer,Tester")).refusal)
    }

    @Test
    fun `roles that are not set or only blanks add no requirement`() {
        listOf(options(), options(" ", "")).forEach { options ->
            assertEquals("Staging", resolve(options).context?.rehearsal?.name?.value())
            assertNull(refusalOf(options))
        }
    }

    @Test
    fun `the lock and the gates decide first and the roles never open a rehearsal`() {
        assertEquals(RehearsalRefusal.NotAvailable, resolve(options("Tester"), rehearsal = "Closed").refusal)
        assertEquals(RehearsalRefusal.NotAvailable, refusalOf(options("Tester"), rehearsal = "Closed"))
        assertEquals(RehearsalRefusal.NotAvailable, resolve(options("Developer"), principal = stranger).refusal)
        assertEquals(RehearsalRefusal.SwitchingNotAllowed, resolve(options("Developer", allowRehearsalSwitching = false)).refusal)
        assertEquals(RehearsalRefusal.SwitchingNotAllowed, refusalOf(options("Developer", allowRehearsalSwitching = false)))
    }

    @Test
    fun `a Development host does not check the roles`() {
        assertEquals("Staging", resolve(options("Developer"), isDevelopment = true).context?.rehearsal?.name?.value())
        assertNull(refusalOf(options("Developer"), isDevelopment = true))
    }

    @Test
    fun `what AuthProxy proves is trusted, as it confirmed the selection with the roles`() {
        val proven = resolve(options("Developer"), proof = ForwardedRehearsalProof("Staging", null, "none"))
        assertEquals("Staging", proven.context?.rehearsal?.name?.value())
        assertEquals(RehearsalTrust.Proof, proven.context?.trust)
    }

    @Test
    fun `what a caller can switch leaves out a rehearsal the roles refuse`() = runBlocking {
        suspend fun describe(options: SwitchingOptions) = SwitchingDiscovery(selection(options), rehearsals, options, false).describe(tester)
        assertEquals("selectable", describe(options("Tester")).rehearsal)
        assertEquals("not-allowed", describe(options("Developer")).rehearsal)
    }

    @Test
    fun `a role that is null is refused when the options are created`() {
        assertThrows(IllegalArgumentException::class.java) { SwitchingOptions(false, true, java.util.Collections.singletonList<String>(null)) }
    }

    @Test
    fun `the deprecated override settings grant nothing and do not offer selection`() {
        val legacy = SwitchingOptions(false, false, emptyList(), AvailabilityOverridePermission.Widen, listOf("Tester"))
        assertFalse(legacy.isSelectionOffered)
        val overriding = SwitchingOptions(false, true, emptyList(), AvailabilityOverridePermission.Widen, listOf("Tester"))
        assertEquals(AvailabilityOverridePermission.Narrow, resolveWithOverrides(overriding).context?.overridePermission)
    }

    private fun resolveWithOverrides(options: SwitchingOptions): RehearsalResolution = runBlocking {
        RehearsalResolver(rehearsals, policy(false), options, false).resolve(
            RehearsalRequest(
                tester,
                mapOf(RehearsalHeaders.REHEARSAL to listOf("Staging"), RehearsalHeaders.AVAILABILITY_OVERRIDES to listOf("v1.0123456789abcdef.AQ"))
            )
        )
    }
}
