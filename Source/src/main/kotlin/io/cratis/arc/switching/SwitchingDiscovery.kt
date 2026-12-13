// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.switching

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.rehearsals.RehearsalContext
import io.cratis.arc.rehearsals.RehearsalSelection
import io.cratis.arc.rehearsals.Rehearsals

/** Tells a caller what it can switch on this host, for `GET /.cratis/me`. */
public class SwitchingDiscovery(
    private val selection: RehearsalSelection,
    private val rehearsals: Rehearsals,
    private val options: SwitchingOptions,
    private val isDevelopment: Boolean
) {
    /**
     * What [principal], in the tenant [tenantId], can switch. `overrides` is the permission the request runs with: inside a
     * rehearsal the one of [current], and `none` in production outside Development.
     */
    @JvmOverloads
    public suspend fun describe(principal: ArcPrincipal, tenantId: String? = null, current: RehearsalContext = RehearsalContext.PRODUCTION): SwitchingStatus {
        val tenant = if (isDevelopment || options.allowTenantSwitching) SwitchingStatus.SELECTABLE else SwitchingStatus.FIXED
        val user = if (isDevelopment) SwitchingStatus.SELECTABLE else SwitchingStatus.FIXED
        val rehearsal: String
        val overrides: AvailabilityOverridePermission
        if (isDevelopment) {
            rehearsal = if (rehearsals.isEmpty) SwitchingStatus.FIXED else SwitchingStatus.SELECTABLE
            overrides = AvailabilityOverridePermission.Widen
        } else {
            rehearsal = when {
                rehearsals.isEmpty -> SwitchingStatus.FIXED
                selection.selectableFor(principal, tenantId).rehearsals.isNotEmpty() -> SwitchingStatus.SELECTABLE
                else -> SwitchingStatus.NOT_ALLOWED
            }
            overrides = if (current.rehearsal != null) current.overridePermission else AvailabilityOverridePermission.None
        }
        return SwitchingStatus(tenant, rehearsal, user, overrides.wireName)
    }
}
