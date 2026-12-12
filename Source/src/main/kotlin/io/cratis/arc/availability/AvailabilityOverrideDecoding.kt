// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

/** The outcome of decoding availability overrides: the [overrides], or why they could not be decoded. */
public class AvailabilityOverrideDecoding internal constructor(
    /** The decoded overrides, or `null` when decoding failed. */
    public val overrides: AvailabilityOverrides?,
    /** Why decoding failed, or `null` when it succeeded. */
    public val failure: OverrideDecodeFailure?
) {
    /** Whether the overrides were decoded. */
    @get:JvmName("isDecoded")
    public val isDecoded: Boolean get() = overrides != null

    override fun toString(): String = overrides?.toString() ?: "Failed($failure)"
}
