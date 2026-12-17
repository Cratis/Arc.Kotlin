// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

/**
 * The request headers for rehearsal admission and availability overrides.
 *
 * Behind AuthProxy, Arc trusts the rehearsal selection and availability overrides only under a proof. [EXPECTED_REHEARSAL]
 * is the caller's claim, not a selection. [BRANCH] is never accepted from a caller.
 */
public object RehearsalHeaders {
    /** The header that selects the rehearsal a request runs in. Absent means production. */
    public const val REHEARSAL: String = "x-cratis-rehearsal"

    /** The header that states the expected rehearsal name or `production` without selecting a rehearsal. */
    public const val EXPECTED_REHEARSAL: String = "x-cratis-expected-rehearsal"

    /** The header naming an application branch. Never selectable from outside; Arc ignores it from callers. */
    public const val BRANCH: String = "x-cratis-branch"

    /** The header carrying the availability overrides of the caller, encoded as `v1.<manifestVersion>.<bits>`. */
    public const val AVAILABILITY_OVERRIDES: String = "x-cratis-availability-overrides"

    /** The header AuthProxy writes with the override permission it confirmed: `none`, `narrow` or `widen`. */
    public const val AVAILABILITY_OVERRIDE_PERMISSION: String = "x-cratis-availability-override-permission"
}
