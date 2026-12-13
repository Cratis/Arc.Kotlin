// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.switching

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.authorization.AuthorizationPolicy
import io.cratis.arc.authorization.AuthorizationResult
import io.cratis.arc.authorization.ConcurrentAuthorizationPolicyRegistry
import io.cratis.arc.rehearsals.RehearsalAccess
import io.cratis.arc.rehearsals.RehearsalContext
import io.cratis.arc.rehearsals.RehearsalSelection
import io.cratis.arc.rehearsals.Rehearsals
import io.cratis.arc.rehearsals.SelectableRehearsals
import io.cratis.arc.rehearsals.rehearsal
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SwitchingDiscoveryTest {
    private val staging = rehearsal("Staging") {
        authorize("Testers")
        allowsOverrides(AvailabilityOverridePermission.Widen) { it.authorize("Testers") }
    }
    private val rehearsals = Rehearsals.of(staging, rehearsal("Demo") { authorize("Testers") }, rehearsal("Closed"))
    private val policies = ConcurrentAuthorizationPolicyRegistry().also { registry ->
        registry.register("Testers", AuthorizationPolicy { principal ->
            if (principal.isInRole("Tester")) AuthorizationResult.success() else AuthorizationResult.failure("Not a tester.")
        })
    }
    private val tester = ArcPrincipal("ada", true, setOf("Tester"))
    private val stranger = ArcPrincipal("bob", true)
    private val options = SwitchingOptions(allowRehearsalSwitching = true)

    private fun selection(options: SwitchingOptions = this.options, isDevelopment: Boolean = false, rehearsals: Rehearsals = this.rehearsals) =
        RehearsalSelection(rehearsals, DefaultSwitchingPolicy(null, policies, isDevelopment), options, isDevelopment)

    private fun discovery(options: SwitchingOptions = this.options, isDevelopment: Boolean = false, rehearsals: Rehearsals = this.rehearsals) =
        SwitchingDiscovery(selection(options, isDevelopment, rehearsals), rehearsals, options, isDevelopment)

    @Test
    fun `a caller may select the rehearsals whose gates it passes, with the permission inside the one it asks for`() = runBlocking {
        assertEquals(SelectableRehearsals(listOf("Demo", "Staging"), "none"), selection().selectableFor(tester, null))
        assertEquals(SelectableRehearsals(listOf("Demo", "Staging"), "widen"), selection().selectableFor(tester, null, "staging"))
        assertEquals(SelectableRehearsals(listOf("Demo", "Staging"), "none"), selection().selectableFor(tester, null, "Demo"))
    }

    @Test
    fun `the rehearsal asked for carries why it is refused`() = runBlocking {
        assertEquals(SelectableRehearsals(emptyList(), "none", "forbidden"), selection().selectableFor(stranger, null, "Staging"))
        assertEquals(SelectableRehearsals(listOf("Demo", "Staging"), "none", "forbidden"), selection().selectableFor(tester, null, "Closed"))
        assertEquals(SelectableRehearsals(listOf("Demo", "Staging"), "none", "undeclared"), selection().selectableFor(tester, null, "Other"))
        assertEquals(
            SelectableRehearsals(emptyList(), "none", "switching-not-allowed"),
            selection(SwitchingOptions.NONE).selectableFor(tester, null, "Staging")
        )
        assertEquals(RehearsalAccess.Forbidden, selection(SwitchingOptions.NONE).accessTo(tester, null, staging))
    }

    @Test
    fun `a Development host lets everything be switched`() = runBlocking {
        assertEquals(SwitchingStatus("selectable", "selectable", "selectable", "widen"), discovery(SwitchingOptions.NONE, isDevelopment = true).describe(stranger))
        assertEquals("fixed", discovery(SwitchingOptions.NONE, isDevelopment = true, rehearsals = Rehearsals.NONE).describe(stranger).rehearsal)
    }

    @Test
    fun `outside Development the gates decide, and overrides are the permission the request runs with`() = runBlocking {
        assertEquals(SwitchingStatus("fixed", "selectable", "fixed", "none"), discovery().describe(tester))
        val inStaging = RehearsalContext(staging, null, AvailabilityOverridePermission.Widen)
        assertEquals(SwitchingStatus("fixed", "selectable", "fixed", "widen"), discovery().describe(tester, null, inStaging))
        assertEquals(SwitchingStatus("fixed", "not-allowed", "fixed", "none"), discovery().describe(stranger))
        assertEquals(SwitchingStatus("fixed", "fixed", "fixed", "none"), discovery(SwitchingOptions.NONE, rehearsals = Rehearsals.NONE).describe(tester))
        assertEquals("selectable", discovery(options.copy(allowTenantSwitching = true)).describe(stranger).tenant)
    }
}
