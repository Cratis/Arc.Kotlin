// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

/** What a caller's override says about an audience or a part, with its two-bit value in the override encoding. */
public enum class AvailabilitySwitch(
    /** The two-bit value: `00` none, `01` on, `10` off. */
    public val bits: Int
) {
    /** Not switched. */
    None(0),

    /** Switched on. */
    On(1),

    /** Switched off. */
    Off(2)
}
