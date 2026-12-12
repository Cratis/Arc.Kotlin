// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.auditing

/** An action Arc audits, with its stable event identifier. */
public enum class AuditAction(
    /** The stable event identifier, the same in every Arc implementation. */
    public val eventId: Int
) {
    /** A caller's selection of a rehearsal was confirmed. */
    RehearsalSelectionConfirmed(9100),

    /** A caller's selection of a rehearsal was refused. */
    RehearsalSelectionRefused(9101),

    /** A rehearsal selection made earlier was refused when it was revalidated. */
    RehearsalRevalidationRefused(9102),

    /** A caller's selection of a tenant was confirmed. */
    TenantSelectionConfirmed(9103),

    /** A caller's selection of a tenant was refused. */
    TenantSelectionRefused(9104),

    /** A tenant selection made earlier was refused when it was revalidated. */
    TenantRevalidationRefused(9105),

    /** A request was accepted directly in a rehearsal, on a Development host or by the switching policy. */
    NonDefaultContextAccepted(9106),

    /** A request applied availability overrides. */
    AvailabilityOverridesUsed(9107)
}
