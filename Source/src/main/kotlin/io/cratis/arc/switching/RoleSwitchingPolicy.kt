// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.switching

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.rehearsals.RehearsalDefinition

/**
 * The default [SwitchingPolicy]: an authenticated caller in any of the configured roles, or any authenticated caller when
 * no role is configured. An anonymous caller can never switch.
 */
public class RoleSwitchingPolicy(private val options: SwitchingOptions) : SwitchingPolicy {
    override fun canSelectRehearsal(principal: ArcPrincipal, rehearsal: RehearsalDefinition): Boolean =
        options.allowRehearsalSwitching && isInAnyRole(principal, options.rehearsalRoles)

    override fun overridePermissionFor(principal: ArcPrincipal): AvailabilityOverridePermission =
        if (isInAnyRole(principal, options.overrideRoles)) options.overridePermission else AvailabilityOverridePermission.None

    private fun isInAnyRole(principal: ArcPrincipal, roles: List<String>): Boolean {
        if (!principal.isAuthenticated) return false
        val required = roles.map(String::trim).filter(String::isNotEmpty)
        return required.isEmpty() || required.any(principal::isInRole)
    }
}
