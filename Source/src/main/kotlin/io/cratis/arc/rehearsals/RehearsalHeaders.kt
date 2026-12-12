// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

/**
 * The request headers that select a rehearsal and carry availability overrides.
 *
 * Behind AuthProxy, Arc accepts these headers only when the request is proven to come through AuthProxy, which strips them
 * from callers and writes its own. [BRANCH] is never accepted from a caller.
 */
public object RehearsalHeaders {
    /** The header that selects the rehearsal a request runs in. Absent means production. */
    public const val REHEARSAL: String = "x-cratis-rehearsal"

    /** The header naming an application branch. Never selectable from outside; Arc ignores it from callers. */
    public const val BRANCH: String = "x-cratis-branch"

    /** The header carrying the availability overrides of the caller, encoded as `v1.<manifestVersion>.<bits>`. */
    public const val AVAILABILITY_OVERRIDES: String = "x-cratis-availability-overrides"

    /** The header AuthProxy writes with the override permission it confirmed: `none`, `narrow` or `widen`. */
    public const val AVAILABILITY_OVERRIDE_PERMISSION: String = "x-cratis-availability-override-permission"
}
