// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springdata.mongodb.overlays

import com.mongodb.MongoNamespace
import com.mongodb.client.MongoDatabase
import com.mongodb.client.model.Filters
import com.mongodb.client.model.Projections
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlayLayer
import java.util.function.Function
import org.bson.BsonDocument
import org.bson.BsonString

/**
 * Reads the tombstones Chronicle keeps for a rehearsal or branch with its event store data, one document per instance
 * with the `suffix` of its read models, the `container` (the collection name) and the canonical `key`:
 *
 * - a rehearsal: `branch-tombstones` in its own database, `{event store}+es+{namespace}~{rehearsal}`;
 * - a branch of production: `branch-tombstones~{branch}` in `{event store}+es+{namespace}`;
 * - a branch of a rehearsal: `branch-tombstones~{branch}` in the rehearsal's database.
 *
 * Chronicle keeps the read models of the default namespace in `{event store}` and those of another namespace in
 * `{event store}+{namespace}`, so the event store and the namespace are read from the name of the read model database.
 *
 * @param eventStore The name of the event store, when the read model database is not named after it.
 */
public class ChronicleMongoReadModelTombstones @JvmOverloads constructor(
    private val eventStore: String? = null
) : MongoReadModelTombstones {
    override fun location(readModels: MongoDatabase, layer: ReadModelOverlayLayer): MongoNamespace {
        val database = readModels.name
        val separator = database.indexOf(NAMESPACE_SEPARATOR)
        val store = eventStore ?: if (separator < 0) database else database.substring(0, separator)
        val namespace = if (separator < 0) DEFAULT_NAMESPACE else database.substring(separator + 1)
        return MongoNamespace("$store+es+${layer.eventStoreNamespace(namespace)}", layer.eventStoreName(COLLECTION_NAME))
    }

    override fun removed(
        readModels: MongoDatabase,
        layer: ReadModelOverlayLayer,
        collection: String,
        databaseNamed: Function<String, MongoDatabase>
    ): Collection<String> {
        val location = location(readModels, layer)
        return databaseNamed.apply(location.databaseName)
            .getCollection(location.collectionName, BsonDocument::class.java)
            .find(Filters.and(Filters.eq("suffix", layer.suffix), Filters.eq("container", collection)))
            .projection(Projections.fields(Projections.include("key"), Projections.excludeId()))
            .mapNotNull { (it["key"] as? BsonString)?.value }
    }

    public companion object {
        /** The name of the collection Chronicle keeps the tombstones in. */
        public const val COLLECTION_NAME: String = "branch-tombstones"

        /** The name of Chronicle's default namespace. */
        public const val DEFAULT_NAMESPACE: String = "Default"

        private const val NAMESPACE_SEPARATOR = '+'
    }
}
