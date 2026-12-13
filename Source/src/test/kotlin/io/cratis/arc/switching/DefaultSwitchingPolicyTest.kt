// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.switching

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.authorization.AuthorizationPolicy
import io.cratis.arc.authorization.AuthorizationResult
import io.cratis.arc.authorization.ConcurrentAuthorizationPolicyRegistry
import io.cratis.arc.availability.AvailabilityOptions
import io.cratis.arc.availability.AvailabilityService
import io.cratis.arc.availability.InMemoryAvailability
import io.cratis.arc.rehearsals.RehearsalAccess
import io.cratis.arc.rehearsals.currentRehearsal
import io.cratis.arc.rehearsals.rehearsal
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DefaultSwitchingPolicyTest {
    private val grants = InMemoryAvailability()
    private val availability = AvailabilityService(AvailabilityOptions(audienceSource = grants), emptyList(), emptyList())
    private var policySawRehearsal: Any? = "not evaluated"
    private val policies = ConcurrentAuthorizationPolicyRegistry().also { registry ->
        registry.register("RehearsalUsers", AuthorizationPolicy { principal ->
            policySawRehearsal = currentRehearsal()
            if (principal.isInRole("Tester")) AuthorizationResult.success() else AuthorizationResult.failure("Not a tester.")
        })
    }
    private val tester = ArcPrincipal("ada", true, setOf("Tester"))
    private val developer = ArcPrincipal("bob", true)

    private val staging = rehearsal("Staging") {
        availableFor("Rehearsers")
        authorize("RehearsalUsers")
        allowsOverrides(AvailabilityOverridePermission.Narrow) { it.availableFor("Testers") }
    }

    private fun policy(isDevelopment: Boolean = false) = DefaultSwitchingPolicy(availability, policies, isDevelopment)

    @Test
    fun `a Development host lets everyone select every rehearsal and widen`() = runBlocking {
        assertEquals(RehearsalAccess.Selectable, policy(isDevelopment = true).accessTo(ArcPrincipal.anonymous(), null, rehearsal("Demo")))
        assertEquals(AvailabilityOverridePermission.Widen, policy(isDevelopment = true).overridePermissionFor(developer, null, rehearsal("Demo")))
    }

    @Test
    fun `a rehearsal that declares neither availability nor a policy cannot be selected, nor by an anonymous caller`() = runBlocking {
        assertEquals(RehearsalAccess.Forbidden, policy().accessTo(tester, "acme", rehearsal("Demo")))
        grants.grantToSystem("Rehearsers")
        assertEquals(RehearsalAccess.Forbidden, policy().accessTo(ArcPrincipal.anonymous(), "acme", staging))
    }

    @Test
    fun `availability decides before authorization, with the audiences the caller holds in production`() = runBlocking {
        assertEquals(RehearsalAccess.NotAvailable, policy().accessTo(tester, "acme", staging))

        grants.grantToRehearsal("Staging", "Rehearsers")
        assertEquals(RehearsalAccess.NotAvailable, policy().accessTo(tester, "acme", staging))

        grants.grantToTenant("acme", "Rehearsers")
        assertEquals(RehearsalAccess.Forbidden, policy().accessTo(developer, "acme", staging))
        assertEquals(RehearsalAccess.Selectable, policy().accessTo(tester, "acme", staging))
        assertEquals(RehearsalAccess.NotAvailable, policy().accessTo(tester, "other", staging))
        assertNull(policySawRehearsal)
    }

    @Test
    fun `only one gate declared decides alone, and a policy that is not registered refuses`() = runBlocking {
        val onlyAvailable = rehearsal("Demo") { availableFor("Rehearsers") }
        grants.grantToUser("bob", "Rehearsers")
        assertEquals(RehearsalAccess.Selectable, policy().accessTo(developer, null, onlyAvailable))
        assertEquals(RehearsalAccess.Selectable, policy().accessTo(tester, null, rehearsal("Demo") { authorize("RehearsalUsers") }))
        assertEquals(RehearsalAccess.Forbidden, policy().accessTo(tester, null, rehearsal("Demo") { authorize("Missing") }))
        assertEquals(RehearsalAccess.NotAvailable, DefaultSwitchingPolicy(null, policies).accessTo(developer, null, onlyAvailable))
    }

    @Test
    fun `overrides are permitted only inside a rehearsal that allows them, to callers who pass its override gates`() = runBlocking {
        grants.grantToTenant("acme", "Rehearsers")
        assertEquals(AvailabilityOverridePermission.None, policy().overridePermissionFor(tester, "acme", staging))
        grants.grantToUser("ada", "Testers")
        assertEquals(AvailabilityOverridePermission.Narrow, policy().overridePermissionFor(tester, "acme", staging))
        assertEquals(AvailabilityOverridePermission.None, policy().overridePermissionFor(tester, "acme", rehearsal("Demo") { availableFor("Testers") }))
    }
}
