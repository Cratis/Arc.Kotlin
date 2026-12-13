// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springdata.jpa.overlays

import io.cratis.arc.rehearsals.readmodels.ReadModelOverlayLayer

/**
 * Defines where the read model instances a rehearsal or branch removed are recorded, for read models in a relational
 * database.
 *
 * A rehearsal or branch that removes an instance it sees through from production records a tombstone for it, so the
 * instance stays hidden. [ChronicleJpaReadModelTombstones] reads the tombstones Chronicle keeps; without tombstones,
 * [NONE], no instance is hidden.
 */
public fun interface JpaReadModelTombstones {
    /**
     * The canonical keys of the instances [layer] removed from [table]: the key as invariant text, such as a lowercase
     * UUID, or the canonical encoding of a composite key.
     */
    public fun removed(layer: ReadModelOverlayLayer, table: String): Collection<String>

    public companion object {
        /** No tombstones: no instance a rehearsal or branch removed is hidden. */
        @JvmField
        public val NONE: JpaReadModelTombstones = JpaReadModelTombstones { _, _ -> emptyList() }
    }
}
