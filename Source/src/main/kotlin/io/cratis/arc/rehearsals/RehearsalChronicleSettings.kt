// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

/** How a rehearsal relates to Chronicle. */
public data class RehearsalChronicleSettings(
    /** Whether the events of the rehearsal may be merged into production; merging deletes the rehearsal. Off by default. */
    public val allowMerge: Boolean
) {
    public companion object {
        /** A rehearsal that cannot be merged. */
        @JvmField
        public val DEFAULT: RehearsalChronicleSettings = RehearsalChronicleSettings(false)
    }
}
