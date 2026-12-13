// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

/**
 * Whether a caller may select a rehearsal: availability decides first ("is it there for you"), then authorization ("are
 * you allowed").
 */
public enum class RehearsalAccess(
    /** The value on the wire: `selectable`, `not-available` or `forbidden`. */
    public val wireName: String
) {
    /** The caller may select the rehearsal. */
    Selectable("selectable"),

    /** The rehearsal is not available to the caller; the operator can grant the audiences it is available for. */
    NotAvailable("not-available"),

    /** The caller does not satisfy the rehearsal's policy, or the rehearsal cannot be selected at all; the application owner decides. */
    Forbidden("forbidden");

    /** The refusal this access stands for, or `null` when the rehearsal is selectable. */
    public val refusal: RehearsalRefusal?
        get() = when (this) {
            Selectable -> null
            NotAvailable -> RehearsalRefusal.NotAvailable
            Forbidden -> RehearsalRefusal.NotPermitted
        }
}
