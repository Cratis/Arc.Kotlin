// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.switching

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.rehearsals.RehearsalAccess
import io.cratis.arc.rehearsals.RehearsalDefinition

/**
 * Decides, per rehearsal, whether a caller may select it and how far the caller may override availability inside it.
 *
 * It is asked outside Development on a host reached without AuthProxy (when the application lock
 * [SwitchingOptions.allowRehearsalSwitching] is open), and by the confirmation endpoint AuthProxy calls. The default,
 * [DefaultSwitchingPolicy], decides from what the rehearsal declares.
 */
public interface SwitchingPolicy {
    /** Whether [principal], in the tenant [tenantId] (`null` when not known), may select [rehearsal]. */
    public suspend fun accessTo(principal: ArcPrincipal, tenantId: String?, rehearsal: RehearsalDefinition): RehearsalAccess

    /** How far [principal], in the tenant [tenantId], may override availability inside [rehearsal]. */
    public suspend fun overridePermissionFor(principal: ArcPrincipal, tenantId: String?, rehearsal: RehearsalDefinition): AvailabilityOverridePermission
}
