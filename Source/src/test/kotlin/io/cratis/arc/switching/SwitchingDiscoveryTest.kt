// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.switching

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.rehearsals.RehearsalSelection
import io.cratis.arc.rehearsals.Rehearsals
import io.cratis.arc.rehearsals.SelectableRehearsals
import io.cratis.arc.rehearsals.rehearsal
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SwitchingDiscoveryTest {
    private val rehearsals = Rehearsals.of(rehearsal("Staging"), rehearsal("Demo"))
    private val tester = ArcPrincipal("ada", true, setOf("Tester"))
    private val stranger = ArcPrincipal("bob", true)
    private val options = SwitchingOptions(
        allowRehearsalSwitching = true,
        rehearsalRoles = listOf("Tester"),
        overridePermission = AvailabilityOverridePermission.Widen,
        overrideRoles = listOf("Tester")
    )

    private fun selection(options: SwitchingOptions = this.options) = RehearsalSelection(rehearsals, RoleSwitchingPolicy(options), options)

    private fun discovery(options: SwitchingOptions = this.options, isDevelopment: Boolean = false, rehearsals: Rehearsals = this.rehearsals) =
        SwitchingDiscovery(RehearsalSelection(rehearsals, RoleSwitchingPolicy(options), options), rehearsals, RoleSwitchingPolicy(options), options, isDevelopment)

    @Test
    fun `a caller in the rehearsal roles may select every declared rehearsal, by name`() {
        assertEquals(SelectableRehearsals(listOf("Demo", "Staging"), "widen"), selection().selectableFor(tester))
    }

    @Test
    fun `a caller outside the roles, an anonymous caller, or a closed lock selects nothing`() {
        assertEquals(SelectableRehearsals(emptyList(), "none"), selection().selectableFor(stranger))
        assertEquals(SelectableRehearsals(emptyList(), "none"), selection().selectableFor(ArcPrincipal.anonymous()))
        assertEquals(emptyList<String>(), selection(options.copy(allowRehearsalSwitching = false)).selectableFor(tester).rehearsals)
    }

    @Test
    fun `no roles means any authenticated caller`() {
        val open = SwitchingOptions(allowRehearsalSwitching = true, overridePermission = AvailabilityOverridePermission.Narrow)
        assertEquals(SelectableRehearsals(listOf("Demo", "Staging"), "narrow"), selection(open).selectableFor(stranger))
    }

    @Test
    fun `a Development host lets everything be switched`() {
        assertEquals(SwitchingStatus("selectable", "selectable", "selectable", "widen"), discovery(SwitchingOptions.NONE, isDevelopment = true).describe(stranger))
        assertEquals("fixed", discovery(SwitchingOptions.NONE, isDevelopment = true, rehearsals = Rehearsals.NONE).describe(stranger).rehearsal)
    }

    @Test
    fun `outside Development the policy decides, and a host without rehearsals has nothing to switch`() {
        assertEquals(SwitchingStatus("fixed", "selectable", "fixed", "widen"), discovery().describe(tester))
        assertEquals(SwitchingStatus("fixed", "not-allowed", "fixed", "none"), discovery().describe(stranger))
        assertEquals(SwitchingStatus("fixed", "fixed", "fixed", "none"), discovery(SwitchingOptions.NONE, rehearsals = Rehearsals.NONE).describe(tester))
        assertEquals("selectable", discovery(options.copy(allowTenantSwitching = true)).describe(stranger).tenant)
    }
}
