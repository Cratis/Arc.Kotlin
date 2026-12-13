// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.availability.AvailabilityOptions
import io.cratis.arc.availability.AvailabilityService
import io.cratis.arc.availability.InMemoryAvailability
import io.cratis.arc.switching.AvailabilityOverridePermission
import io.cratis.arc.switching.DefaultSwitchingPolicy
import io.cratis.arc.switching.SwitchingOptions
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RehearsalResolverTest {
    private val rehearsals = Rehearsals.of(
        rehearsal("Staging") {
            availableFor("Rehearsers")
            allowsOverrides(AvailabilityOverridePermission.Narrow) { it.availableFor("Rehearsers") }
        },
        rehearsal("Closed") { availableFor("Nobody") }
    )
    private val grants = InMemoryAvailability().also { it.grantToUser("ada", "Rehearsers") }
    private val availability = AvailabilityService(AvailabilityOptions(audienceSource = grants), emptyList(), emptyList())
    private val tester = ArcPrincipal("ada", true, setOf("Tester"))
    private val stranger = ArcPrincipal("bob", true)
    private val anonymous = ArcPrincipal.anonymous()
    private val overrides = "v1.0123456789abcdef.AQ"

    private val switching = SwitchingOptions(allowRehearsalSwitching = true)

    private class Resolver(private val resolver: RehearsalResolver) {
        fun resolve(request: RehearsalRequest) = runBlocking { resolver.resolve(request) }
    }

    private fun resolver(
        options: SwitchingOptions = switching,
        isDevelopment: Boolean = false,
        forwardedIdentity: Boolean = false
    ) = Resolver(RehearsalResolver(rehearsals, DefaultSwitchingPolicy(availability, null, isDevelopment), options, isDevelopment, forwardedIdentity))

    private fun request(
        principal: ArcPrincipal = tester,
        rehearsal: List<String> = emptyList(),
        overrides: List<String> = emptyList(),
        proof: ForwardedRehearsalProof? = null
    ) = RehearsalRequest(
        principal,
        mapOf("X-Cratis-Rehearsal" to rehearsal, RehearsalHeaders.AVAILABILITY_OVERRIDES to overrides, RehearsalHeaders.BRANCH to listOf("main")),
        proof
    )

    @Test
    fun `a request without headers runs in production and the branch header is never read`() {
        val resolution = resolver().resolve(request())
        val context = resolution.context!!
        assertTrue(context.isProduction)
        assertFalse(context.isNonDefault)
        assertEquals(RehearsalTrust.Default, context.trust)
        assertFalse(resolution.overridesDropped)
    }

    @Test
    fun `a rehearsal header sent twice or holding an invalid name is malformed`() {
        assertEquals(RehearsalRefusal.Malformed, resolver().resolve(request(rehearsal = listOf("Staging", "Staging"))).refusal)
        assertEquals(RehearsalRefusal.Malformed, resolver().resolve(request(rehearsal = listOf("Production"))).refusal)
        assertEquals(RehearsalRefusal.Malformed, resolver(isDevelopment = true).resolve(request(rehearsal = listOf("not valid"))).refusal)
    }

    @Test
    fun `what AuthProxy proves is trusted as written`() {
        val resolution = resolver(forwardedIdentity = true).resolve(
            request(principal = anonymous, rehearsal = listOf("Other"), proof = ForwardedRehearsalProof("staging", overrides, "narrow"))
        )
        val context = resolution.context!!
        assertEquals("Staging", context.name?.value())
        assertEquals(overrides, context.availabilityOverrides)
        assertEquals(AvailabilityOverridePermission.Narrow, context.overridePermission)
        assertEquals(RehearsalTrust.Proof, context.trust)
    }

    @Test
    fun `a proven permission that is not a known value means none and drops the overrides`() {
        val resolution = resolver(forwardedIdentity = true).resolve(request(proof = ForwardedRehearsalProof(null, overrides, "Widen")))
        val context = resolution.context!!
        assertEquals(AvailabilityOverridePermission.None, context.overridePermission)
        assertNull(context.availabilityOverrides)
        assertTrue(resolution.overridesDropped)
    }

    @Test
    fun `a Development host accepts the headers as sent and lets the caller widen`() {
        val context = resolver(SwitchingOptions.NONE, isDevelopment = true)
            .resolve(request(principal = anonymous, rehearsal = listOf("staging"), overrides = listOf(overrides))).context!!
        assertEquals("Staging", context.name?.value())
        assertEquals(AvailabilityOverridePermission.Widen, context.overridePermission)
        assertEquals(RehearsalTrust.Development, context.trust)
        assertEquals(overrides, context.availabilityOverrides)
    }

    @Test
    fun `a Development host refuses a rehearsal the application does not declare`() {
        assertEquals(RehearsalRefusal.Undeclared, resolver(isDevelopment = true).resolve(request(rehearsal = listOf("Demo"))).refusal)
    }

    @Test
    fun `behind AuthProxy a rehearsal header without the proof is refused and overrides are dropped`() {
        assertEquals(RehearsalRefusal.NotProven, resolver(forwardedIdentity = true).resolve(request(rehearsal = listOf("Staging"))).refusal)
        val production = resolver(forwardedIdentity = true).resolve(request(overrides = listOf(overrides)))
        assertEquals(RehearsalContext.PRODUCTION, production.context)
        assertTrue(production.overridesDropped)
    }

    @Test
    fun `outside Development the application lock and the rehearsal's gates decide`() {
        assertEquals(RehearsalRefusal.Undeclared, resolver().resolve(request(rehearsal = listOf("Demo"))).refusal)
        assertEquals(
            RehearsalRefusal.SwitchingNotAllowed,
            resolver(switching.copy(allowRehearsalSwitching = false)).resolve(request(rehearsal = listOf("Staging"))).refusal
        )
        assertEquals(RehearsalRefusal.NotAvailable, resolver().resolve(request(principal = stranger, rehearsal = listOf("Staging"))).refusal)
        assertEquals(RehearsalRefusal.NotAvailable, resolver().resolve(request(rehearsal = listOf("Closed"))).refusal)
        assertEquals(RehearsalRefusal.NotPermitted, resolver().resolve(request(principal = anonymous, rehearsal = listOf("Staging"))).refusal)

        val context = resolver().resolve(request(rehearsal = listOf("Staging"), overrides = listOf(overrides))).context!!
        assertEquals("Staging", context.name?.value())
        assertEquals(RehearsalTrust.Policy, context.trust)
        assertEquals(AvailabilityOverridePermission.Narrow, context.overridePermission)
    }

    @Test
    fun `overrides a caller has no permission for are dropped, never refused`() {
        val resolution = resolver().resolve(request(principal = stranger, overrides = listOf(overrides)))
        assertEquals(RehearsalContext.PRODUCTION, resolution.context)
        assertTrue(resolution.overridesDropped)

        val withoutPermission = rehearsals.find("Closed")!!
        val inClosed = RehearsalResolver(
            Rehearsals.of(withoutPermission.copy(access = rehearsals.find("Staging")!!.access)),
            DefaultSwitchingPolicy(availability, null),
            switching,
            false
        )
        val context = runBlocking { inClosed.resolve(request(rehearsal = listOf("Closed"), overrides = listOf(overrides))) }.context!!
        assertEquals("Closed", context.name?.value())
        assertNull(context.availabilityOverrides)

        val twice = resolver().resolve(request(overrides = listOf(overrides, overrides)))
        assertNull(twice.context!!.availabilityOverrides)
        assertTrue(twice.overridesDropped)
    }

    @Test
    fun `production always runs as declared outside Development, even for a caller who may override inside a rehearsal`() {
        val resolution = resolver().resolve(request(overrides = listOf(overrides)))
        assertEquals(RehearsalContext.PRODUCTION, resolution.context)
        assertTrue(resolution.overridesDropped)
    }
}
