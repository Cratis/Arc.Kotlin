// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.switching

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.rehearsals.RehearsalDefinition

/**
 * Decides, per request, whether a caller may select a rehearsal and how far it may override availability, on a host
 * reached without AuthProxy outside Development.
 *
 * It is asked only when the application lock [SwitchingOptions.allowRehearsalSwitching] is open; it runs on the request
 * thread at request entry.
 */
public interface SwitchingPolicy {
    /** Whether [principal] may run its requests in [rehearsal]. */
    public fun canSelectRehearsal(principal: ArcPrincipal, rehearsal: RehearsalDefinition): Boolean

    /** How far [principal] may override availability for its own requests. */
    public fun overridePermissionFor(principal: ArcPrincipal): AvailabilityOverridePermission
}
