// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.availability.AvailabilityExpression

/**
 * Decides whether the availability gates of a rehearsal hold for a caller. The caller's audiences are evaluated as in
 * production: tenant, user and system grants only, never a rehearsal's preset or rehearsal-level grants, and never the
 * caller's own overrides, so a rehearsal cannot grant access to itself.
 */
public fun interface RehearsalAvailability {
    /** Whether every one of the [gates] holds for [principal] in the tenant [tenantId] (`null` when not known). */
    public suspend fun isAvailableTo(principal: ArcPrincipal, tenantId: String?, gates: List<AvailabilityExpression>): Boolean
}
