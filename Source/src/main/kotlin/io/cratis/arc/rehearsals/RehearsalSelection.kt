// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.switching.AvailabilityOverridePermission
import io.cratis.arc.switching.SwitchingOptions
import io.cratis.arc.switching.SwitchingPolicy

/**
 * What a caller may select: the rehearsals the switching policy lets it run in, and how far it may override availability.
 *
 * AuthProxy confirms a selection against this through `GET /.cratis/rehearsals/selectable` before it writes the headers.
 */
public class RehearsalSelection(
    private val rehearsals: Rehearsals,
    private val policy: SwitchingPolicy,
    private val options: SwitchingOptions
) {
    /** What [principal] may select. An anonymous caller may select nothing. */
    public fun selectableFor(principal: ArcPrincipal): SelectableRehearsals {
        val selectable = if (options.allowRehearsalSwitching && principal.isAuthenticated) {
            rehearsals.all.filter { policy.canSelectRehearsal(principal, it) }.map { it.name.value() }
        } else {
            emptyList()
        }
        val permission = if (principal.isAuthenticated) policy.overridePermissionFor(principal) else AvailabilityOverridePermission.None
        return SelectableRehearsals(selectable, permission.wireName)
    }
}
