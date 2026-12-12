// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

/** Configures how a rehearsal relates to Chronicle. */
public class RehearsalChronicleBuilder internal constructor(allowMerge: Boolean) {
    internal var allowsMerge: Boolean = allowMerge
        private set

    /** Lets the events of the rehearsal be merged into production. Merging deletes the rehearsal. */
    public fun allowMerge(): RehearsalChronicleBuilder = apply { allowsMerge = true }
}
