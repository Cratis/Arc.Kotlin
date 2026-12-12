// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.switching.AvailabilityOverridePermission
import io.cratis.arc.switching.RoleSwitchingPolicy
import io.cratis.arc.switching.SwitchingOptions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RehearsalResolverTest {
    private val rehearsals = Rehearsals.of(rehearsal("Staging"))
    private val tester = ArcPrincipal("ada", true, setOf("Tester"))
    private val stranger = ArcPrincipal("bob", true)
    private val anonymous = ArcPrincipal.anonymous()
    private val overrides = "v1.0123456789abcdef.AQ"

    private val switching = SwitchingOptions(
        allowRehearsalSwitching = true,
        rehearsalRoles = listOf("Tester"),
        overridePermission = AvailabilityOverridePermission.Narrow,
        overrideRoles = listOf("Tester")
    )

    private fun resolver(
        options: SwitchingOptions = switching,
        isDevelopment: Boolean = false,
        forwardedIdentity: Boolean = false
    ) = RehearsalResolver(rehearsals, RoleSwitchingPolicy(options), options, isDevelopment, forwardedIdentity)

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
    fun `outside Development the application lock and the switching policy decide`() {
        assertEquals(RehearsalRefusal.Undeclared, resolver().resolve(request(rehearsal = listOf("Demo"))).refusal)
        assertEquals(
            RehearsalRefusal.SwitchingNotAllowed,
            resolver(switching.copy(allowRehearsalSwitching = false)).resolve(request(rehearsal = listOf("Staging"))).refusal
        )
        assertEquals(RehearsalRefusal.NotPermitted, resolver().resolve(request(principal = stranger, rehearsal = listOf("Staging"))).refusal)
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

        val twice = resolver().resolve(request(overrides = listOf(overrides, overrides)))
        assertNull(twice.context!!.availabilityOverrides)
        assertTrue(twice.overridesDropped)
    }

    @Test
    fun `production with overrides the policy permits is trusted by policy`() {
        val context = resolver().resolve(request(overrides = listOf(overrides))).context!!
        assertTrue(context.isProduction)
        assertTrue(context.isNonDefault)
        assertEquals(RehearsalTrust.Policy, context.trust)
    }
}
