// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

import io.cratis.arc.availability.AvailabilityExpression

/**
 * Who may select a rehearsal, or override availability inside it: the availability gates (every one must hold, evaluated
 * with the caller's production audiences) and the name of an authorization policy the caller must satisfy.
 */
public data class RehearsalGates @JvmOverloads constructor(
    /** The availability gates; every one must hold. */
    public val availability: List<AvailabilityExpression> = emptyList(),
    /** The name of the authorization policy, or `null` for none. */
    public val policy: String? = null
) {
    /** Whether anything is declared. A rehearsal that declares nothing cannot be selected outside Development. */
    @get:JvmName("isDeclared")
    public val isDeclared: Boolean get() = availability.isNotEmpty() || policy != null

    public companion object {
        /** Nothing declared. */
        @JvmField
        public val NONE: RehearsalGates = RehearsalGates()
    }
}
