// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springdata.mongodb.overlays

import io.cratis.arc.rehearsals.readmodels.ReadModelOverlay
import java.util.UUID
import org.bson.BsonArray
import org.bson.BsonBinary
import org.bson.BsonDocument
import org.bson.BsonInt32
import org.bson.BsonInt64
import org.bson.BsonObjectId
import org.bson.BsonString
import org.bson.BsonValue
import org.bson.UuidRepresentation
import org.bson.types.ObjectId

/**
 * Builds the aggregation stages that read a collection through a [ReadModelOverlay].
 *
 * The stages run on production's collection. Its documents, less those a layer removed (and, for a branch of production,
 * those changed after the fork point), are unioned with each layer's collection, `{collection}~{suffix}`, less what a
 * nearer layer removed. Every document is marked with its layer, and of the documents sharing an `_id` the one of the
 * nearest layer is kept: the rehearsal's or branch's version shadows production's.
 *
 * Only then are the query's filter, sort, skip and limit applied, so a document a layer changed is filtered on what the
 * layer has, never on what production has, and paging and counts see the overlaid collection.
 */
public object MongoOverlayPipeline {
    /** The field each document is marked with the index of its layer in, production being the highest. */
    public const val LAYER_FIELD: String = "__cratisOverlayLayer"

    /** The field Chronicle keeps the sequence number of the last event an instance handled in. */
    public const val LAST_HANDLED_EVENT_SEQUENCE_NUMBER_FIELD: String = "__lastHandledEventSequenceNumber"

    private const val DOCUMENT_FIELD = "__cratisOverlayDocument"
    private const val OBJECT_ID_LENGTH = 24

    /**
     * Builds the stages.
     *
     * @param collection The name production has for the collection.
     * @param overlay The overlay to read through.
     * @param removed The identifiers each layer removed, nearest layer first.
     * @return The stages, to be followed by those of the query.
     */
    @JvmStatic
    public fun stages(collection: String, overlay: ReadModelOverlay, removed: List<Collection<BsonValue>>): List<BsonDocument> {
        val layers = overlay.layers.size
        val stages = ArrayList<BsonDocument>()
        stages += without(removed.take(layers).flatten())
        overlay.forkPoint?.let { forkPoint ->
            stages += BsonDocument(
                "\$match",
                BsonDocument(
                    "\$or",
                    BsonArray(
                        listOf(
                            BsonDocument(LAST_HANDLED_EVENT_SEQUENCE_NUMBER_FIELD, BsonDocument("\$exists", org.bson.BsonBoolean.FALSE)),
                            BsonDocument(LAST_HANDLED_EVENT_SEQUENCE_NUMBER_FIELD, BsonDocument("\$lte", BsonInt64(forkPoint)))
                        )
                    )
                )
            )
        }
        stages += mark(layers)
        for (layer in 0 until layers) {
            val pipeline = BsonArray(without(removed.take(layer).flatten()) + mark(layer))
            stages += BsonDocument(
                "\$unionWith",
                BsonDocument("coll", BsonString(overlay.apply(collection, layer))).append("pipeline", pipeline)
            )
        }
        stages += BsonDocument("\$sort", BsonDocument("_id", BsonInt32(1)).append(LAYER_FIELD, BsonInt32(1)))
        stages += BsonDocument(
            "\$group",
            BsonDocument("_id", BsonString("\$_id")).append(DOCUMENT_FIELD, BsonDocument("\$first", BsonString("\$\$ROOT")))
        )
        stages += BsonDocument("\$replaceWith", BsonString("\$$DOCUMENT_FIELD"))
        stages += BsonDocument("\$unset", BsonString(LAYER_FIELD))
        return stages
    }

    /**
     * The `_id` values documents may store for canonical keys: the key as a string, and, when it parses, as a UUID (in
     * the standard and the Java legacy binary representations), a number or an ObjectId.
     *
     * Chronicle records the key of a removed instance as invariant text. The driver does not know the type of the
     * identifier of a document, so every representation the key can have is matched.
     */
    @JvmStatic
    public fun idsFor(keys: Collection<String>): Set<BsonValue> {
        val ids = LinkedHashSet<BsonValue>()
        for (key in keys) {
            ids += BsonString(key)
            runCatching { UUID.fromString(key) }.getOrNull()?.takeIf { it.toString().equals(key, ignoreCase = true) }?.let { uuid ->
                ids += BsonBinary(uuid, UuidRepresentation.STANDARD)
                ids += BsonBinary(uuid, UuidRepresentation.JAVA_LEGACY)
            }
            key.toLongOrNull()?.let { number -> ids += BsonInt64(number) }
            if (key.length == OBJECT_ID_LENGTH && ObjectId.isValid(key)) ids += BsonObjectId(ObjectId(key))
        }
        return ids
    }

    private fun mark(layer: Int) = BsonDocument("\$set", BsonDocument(LAYER_FIELD, BsonInt32(layer)))

    private fun without(ids: Collection<BsonValue>): List<BsonDocument> {
        val all = ids.distinct()
        return if (all.isEmpty()) emptyList() else listOf(BsonDocument("\$match", BsonDocument("_id", BsonDocument("\$nin", BsonArray(all)))))
    }
}
