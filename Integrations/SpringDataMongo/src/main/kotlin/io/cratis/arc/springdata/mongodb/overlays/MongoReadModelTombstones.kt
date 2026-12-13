// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springdata.mongodb.overlays

import com.mongodb.MongoNamespace
import com.mongodb.client.MongoDatabase
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlayLayer
import java.util.function.Function

/**
 * Defines where the read model instances a rehearsal or branch removed are recorded.
 *
 * A rehearsal or branch that removes an instance it sees through from production records a tombstone for it, so the
 * instance stays hidden. The default implementation, [ChronicleMongoReadModelTombstones], reads the tombstones
 * Chronicle keeps; declare another bean to read them from somewhere else.
 */
public interface MongoReadModelTombstones {
    /**
     * The collection the tombstones of [layer] are kept in.
     *
     * @param readModels The database the read models are read from.
     * @param layer The layer of the rehearsal or branch.
     * @return The namespace of the collection, or `null` when there is none.
     */
    public fun location(readModels: MongoDatabase, layer: ReadModelOverlayLayer): MongoNamespace?

    /**
     * The canonical keys of the instances [layer] removed from [collection]: the key as invariant text, such as a
     * lowercase UUID.
     *
     * @param readModels The database the read models are read from.
     * @param layer The layer of the rehearsal or branch.
     * @param collection The name production has for the collection.
     * @param databaseNamed Opens another database on the same client and session as [readModels].
     */
    public fun removed(
        readModels: MongoDatabase,
        layer: ReadModelOverlayLayer,
        collection: String,
        databaseNamed: Function<String, MongoDatabase>
    ): Collection<String>
}
