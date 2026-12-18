// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springdata.mongodb.overlays

import com.mongodb.MongoNamespace
import com.mongodb.client.MongoDatabase
import com.mongodb.client.model.changestream.OperationType
import io.cratis.arc.springdata.mongodb.MongoChange
import io.cratis.arc.springdata.mongodb.MongoChangeOperation
import io.cratis.arc.springdata.mongodb.MongoChangeStreamCursor
import java.time.Duration
import java.util.concurrent.TimeUnit
import org.bson.BsonDocument
import org.bson.Document

/** Watches the tombstone namespaces in one event-store database. */
internal class OverlayTombstoneWatch(
    private val database: () -> MongoDatabase,
    private val collections: Set<MongoNamespace>,
) {
    fun open(
        collectionName: String,
        tenantId: String?,
        awaitTime: Duration,
        resumeToken: BsonDocument?,
    ): MongoChangeStreamCursor {
        var stream = database().watch(emptyList(), Document::class.java)
            .maxAwaitTime(awaitTime.toMillis(), TimeUnit.MILLISECONDS)
        if (resumeToken != null) stream = stream.resumeAfter(resumeToken)
        val cursor = stream.cursor()
        return object : MongoChangeStreamCursor {
            override fun next(): MongoChange? {
                val change = cursor.tryNext() ?: return null
                val namespace = change.namespace
                val operation = when {
                    change.operationType == OperationType.INVALIDATE -> MongoChangeOperation.INVALIDATE
                    change.operationType == OperationType.DROP_DATABASE || (namespace != null && namespace in collections) ->
                        MongoChangeOperation.UPDATE
                    else -> return null
                }
                return MongoChange(operation, collectionName, tenantId, null, change.resumeToken)
            }

            override fun close() = cursor.close()
        }
    }
}
