// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.switching

/** How far a caller may override availability for its own requests. Suspensions are never overridable. */
public enum class AvailabilityOverridePermission(
    /** The value on the wire: `none`, `narrow` or `widen`. */
    public val wireName: String
) {
    /** Overrides are dropped. */
    None("none"),

    /** Audiences and parts may be switched off, never on. */
    Narrow("narrow"),

    /** Audiences and parts may be switched on and off. */
    Widen("widen");

    /** The lesser of this permission and [other]. */
    public fun atMost(other: AvailabilityOverridePermission): AvailabilityOverridePermission = if (other.ordinal < ordinal) other else this

    public companion object {
        /** The permission written as [value] (`none`, `narrow` or `widen`, exactly), or `null` for anything else. */
        @JvmStatic
        public fun fromWire(value: String?): AvailabilityOverridePermission? = entries.firstOrNull { it.wireName == value }
    }
}
