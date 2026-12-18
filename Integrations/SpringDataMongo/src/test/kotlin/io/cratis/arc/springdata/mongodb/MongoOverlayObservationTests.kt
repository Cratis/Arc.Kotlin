// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springdata.mongodb

import com.mongodb.MongoCommandException
import com.mongodb.MongoNamespace
import com.mongodb.ServerAddress
import com.mongodb.client.AggregateIterable
import com.mongodb.client.ChangeStreamIterable
import com.mongodb.client.FindIterable
import com.mongodb.client.MongoChangeStreamCursor
import com.mongodb.client.MongoCollection
import com.mongodb.client.MongoCursor
import com.mongodb.client.MongoDatabase
import com.mongodb.client.model.changestream.ChangeStreamDocument
import com.mongodb.client.model.changestream.OperationType
import io.cratis.arc.rehearsals.RehearsalName
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlay
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlays
import io.cratis.arc.rehearsals.readmodels.withReadModelOverlay
import io.cratis.arc.springdata.mongodb.overlays.MongoReadModelOverlays
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.bson.BsonDocument
import org.bson.BsonInt32
import org.bson.BsonString
import org.bson.Document
import org.bson.conversions.Bson
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.RETURNS_SELF
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.springframework.data.mongodb.core.MongoOperations
import org.springframework.data.mongodb.core.query.Query

internal class MongoOverlayObservationTests {
    @Test
    fun `a tombstone alone hides a document from a subscriber and removing it restores the document`() = runBlocking {
        val store = Store()
        withReadModelOverlay(ReadModelOverlay.forRehearsal(RehearsalName("Staging"))) {
            store.query.use { query ->
                val snapshots = query.observe(MongoTaskReadModel::class.java).produceIn(this)
                try {
                    withTimeout(2_000) {
                        assertEquals(listOf("a"), snapshots.receive().map(MongoTaskReadModel::getId))
                        store.readModels.opened.await()
                        store.tombstones.opened.await()
                        store.setRemoved(true)
                        assertEquals(emptyList<MongoTaskReadModel>(), snapshots.receive())
                        store.setRemoved(false)
                        assertEquals(listOf("a"), snapshots.receive().map(MongoTaskReadModel::getId))
                    }
                } finally {
                    snapshots.cancel()
                }
            }
        }
    }

    @Test
    fun `production observations do not open a tombstone stream`() = runBlocking {
        val store = Store()
        store.query.use { query ->
            val snapshots = query.observe(MongoTaskReadModel::class.java).produceIn(this)
            try {
                withTimeout(2_000) {
                    assertEquals(listOf("a"), snapshots.receive().map(MongoTaskReadModel::getId))
                    store.readModels.opened.await()
                    store.setRemoved(true)
                    store.readModels.emit(OperationType.INSERT, MongoNamespace("Shop", "tasks"))
                    store.readModels.read.await()
                    verifyNoInteractions(store.eventStore)
                }
            } finally {
                snapshots.cancel()
            }
        }
    }

    @Test
    fun `a transient tombstone watch failure does not prevent a catch-up snapshot`() = runBlocking {
        val store = Store()
        val failedOpen = CompletableDeferred<Unit>()
        val reopen = CountDownLatch(1)
        `when`(store.tombstones.iterable.cursor()).thenAnswer {
            failedOpen.complete(Unit)
            error("transient open failure")
        }.thenAnswer {
            check(reopen.await(2, TimeUnit.SECONDS))
            store.tombstones.open()
        }

        withReadModelOverlay(ReadModelOverlay.forRehearsal(RehearsalName("Staging"))) {
            store.query.use { query ->
                val snapshots = query.observe(MongoTaskReadModel::class.java).produceIn(this)
                try {
                    withTimeout(2_000) {
                        assertEquals(listOf("a"), snapshots.receive().map(MongoTaskReadModel::getId))
                        failedOpen.await()
                        store.setRemoved(true, notify = false)
                        reopen.countDown()
                        assertEquals(emptyList<MongoTaskReadModel>(), snapshots.receive())
                    }
                } finally {
                    reopen.countDown()
                    snapshots.cancel()
                }
            }
        }
    }

    @Test
    fun `a database without tombstone change stream support still delivers read model changes`() = runBlocking {
        val store = Store()
        val failedOpen = CompletableDeferred<Unit>()
        val unsupported = MongoCommandException(BsonDocument("code", BsonInt32(40573)), ServerAddress())
        `when`(store.tombstones.iterable.cursor()).thenAnswer {
            failedOpen.complete(Unit)
            throw unsupported
        }

        withReadModelOverlay(ReadModelOverlay.forRehearsal(RehearsalName("Staging"))) {
            store.query.use { query ->
                val snapshots = query.observe(MongoTaskReadModel::class.java).produceIn(this)
                try {
                    withTimeout(2_000) {
                        assertEquals(listOf("a"), snapshots.receive().map(MongoTaskReadModel::getId))
                        failedOpen.await()
                        store.setRemoved(true, notify = false)
                        store.readModels.emit(OperationType.UPDATE, MongoNamespace("Shop", "tasks~staging"))
                        assertEquals(emptyList<MongoTaskReadModel>(), snapshots.receive())
                    }
                } finally {
                    snapshots.cancel()
                }
            }
        }
    }

    private class Store {
        private val database: MongoDatabase = mock()
        val eventStore: MongoDatabase = mock()
        val readModels = Stream()
        val tombstones = Stream()
        private val removed = AtomicBoolean()
        private val task = MongoTaskReadModel("a", "Task A")
        private val tombstoneLocation = MongoNamespace("Shop+es+Default~staging", "branch-tombstones")
        val query: MongoObservableQuery

        init {
            val collection: MongoCollection<Document> = mock()
            `when`(database.name).thenReturn("Shop")
            `when`(database.getCollection("tasks")).thenReturn(collection)
            `when`(collection.namespace).thenReturn(MongoNamespace("Shop", "tasks"))
            `when`(collection.documentClass).thenReturn(Document::class.java)
            `when`(collection.watch()).thenReturn(readModels.iterable)
            `when`(database.watch(anyList<Bson>(), eq(Document::class.java))).thenReturn(readModels.iterable)
            `when`(eventStore.watch(anyList<Bson>(), eq(Document::class.java))).thenReturn(tombstones.iterable)
            stubSnapshots(collection)
            stubTombstones()

            val wrapped = MongoReadModelOverlays.wrap(database, { name ->
                assertEquals(tombstoneLocation.databaseName, name)
                eventStore
            })
            val operations: MongoOperations = mock()
            `when`(operations.getCollectionName(MongoTaskReadModel::class.java)).thenReturn("tasks")
            val wrappedCollection = wrapped.getCollection("tasks")
            `when`(operations.getCollection("tasks")).thenReturn(wrappedCollection)
            `when`(operations.find(Query(), MongoTaskReadModel::class.java)).thenAnswer {
                if (ReadModelOverlays.current().isProduction) listOf(task)
                else wrappedCollection.find(MongoTaskReadModel::class.java).into(mutableListOf<MongoTaskReadModel>())
            }
            val options = MongoObservationOptions(cursorAwaitTime = Duration.ofMillis(5))
            val resolver = MongoOperationsResolver { operations }
            val source = SpringDataMongoChangeStreamSource(resolver, options)
            query = MongoObservableQuery(resolver, ReconnectingMongoChangeStreamWatcher(source, options))
        }

        fun setRemoved(value: Boolean, notify: Boolean = true) {
            removed.set(value)
            if (notify) tombstones.emit(if (value) OperationType.INSERT else OperationType.DELETE, tombstoneLocation)
        }

        private fun stubSnapshots(collection: MongoCollection<Document>) {
            `when`(collection.aggregate(anyList<Bson>(), eq(MongoTaskReadModel::class.java))).thenAnswer { call ->
                val stages = call.getArgument<List<BsonDocument>>(0)
                val hidden = stages.any {
                    it["\$match"]?.asDocument()?.get("_id")?.asDocument()?.getArray("\$nin")?.contains(BsonString("a")) == true
                }
                val result: AggregateIterable<MongoTaskReadModel> = mock()
                `when`(result.allowDiskUse(true)).thenReturn(result)
                `when`(result.into(mutableListOf())).thenReturn(if (hidden) mutableListOf() else mutableListOf(task))
                result
            }
        }

        private fun stubTombstones() {
            val collection: MongoCollection<BsonDocument> = mock()
            val find: FindIterable<BsonDocument> = mock()
            `when`(eventStore.getCollection(tombstoneLocation.collectionName, BsonDocument::class.java)).thenReturn(collection)
            `when`(collection.find(any(Bson::class.java))).thenReturn(find)
            `when`(find.projection(any(Bson::class.java))).thenReturn(find)
            `when`(find.iterator()).thenAnswer {
                val cursor: MongoCursor<BsonDocument> = mock()
                if (removed.get()) {
                    `when`(cursor.hasNext()).thenReturn(true, false)
                    `when`(cursor.next()).thenReturn(BsonDocument("key", BsonString("a")))
                }
                cursor
            }
        }
    }

    private class Stream {
        private val events = LinkedBlockingQueue<ChangeStreamDocument<Document>>()
        val opened = CompletableDeferred<Unit>()
        val read = CompletableDeferred<Unit>()
        val iterable: ChangeStreamIterable<Document> = mock(RETURNS_SELF)
        private val cursor: MongoChangeStreamCursor<ChangeStreamDocument<Document>> = mock()

        init {
            `when`(iterable.cursor()).thenAnswer { open() }
            `when`(cursor.tryNext()).thenAnswer {
                events.poll(5, TimeUnit.MILLISECONDS)?.also { read.complete(Unit) }
            }
        }

        fun open(): MongoChangeStreamCursor<ChangeStreamDocument<Document>> {
            opened.complete(Unit)
            return cursor
        }

        fun emit(operation: OperationType, location: MongoNamespace) {
            val event: ChangeStreamDocument<Document> = mock()
            `when`(event.operationType).thenReturn(operation)
            `when`(event.namespace).thenReturn(location)
            events.add(event)
        }
    }
}
