// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springdata.mongodb.overlays

import com.mongodb.client.AggregateIterable
import com.mongodb.client.ChangeStreamIterable
import com.mongodb.client.ClientSession
import com.mongodb.client.DistinctIterable
import com.mongodb.client.FindIterable
import com.mongodb.client.MongoCollection
import com.mongodb.client.MongoDatabase
import com.mongodb.client.MongoIterable
import com.mongodb.client.model.CountOptions
import com.mongodb.client.model.EstimatedDocumentCountOptions
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlay
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit
import org.bson.BsonArray
import org.bson.BsonDocument
import org.bson.BsonDocumentReader
import org.bson.BsonInt32
import org.bson.BsonString
import org.bson.BsonValue
import org.bson.Document
import org.bson.codecs.DecoderContext
import org.bson.conversions.Bson

/**
 * Reads one collection through the overlay of the current work; see [MongoReadModelOverlays].
 */
internal class OverlayCollection(
    private val collection: MongoCollection<*>,
    private val database: MongoDatabase,
    private val sources: MongoReadModelOverlays.OverlaySources
) : InvocationHandler, MongoReadModelOverlays.Wrapper {
    override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
        MongoReadModelOverlays.objectMethod(proxy, method, args, collection)?.let { return it.value }
        val overlay = sources.overlay.get()
        if (!overlay.isProduction) {
            val arguments = args ?: emptyArray()
            when (method.name) {
                "find" -> return find(overlay, arguments)
                "countDocuments" -> return countDocuments(overlay, arguments)
                "estimatedDocumentCount" -> return estimatedDocumentCount(overlay, arguments)
                "distinct" -> return distinct(overlay, arguments)
                "aggregate" -> return aggregate(overlay, arguments)
                "watch" -> return watch(overlay, arguments)
            }
        }
        return when (val result = MongoReadModelOverlays.call(collection, method, args)) {
            is MongoCollection<*> -> MongoReadModelOverlays.proxy(MongoCollection::class.java, OverlayCollection(result, database, sources))
            else -> result
        }
    }

    private fun find(overlay: ReadModelOverlay, arguments: Array<out Any?>): FindIterable<*> {
        val call = Call.of(arguments, collection.documentClass)
        return MongoReadModelOverlays.proxy(FindIterable::class.java, OverlayFind(this, overlay, call))
    }

    private fun countDocuments(overlay: ReadModelOverlay, arguments: Array<out Any?>): Long {
        val call = Call.of(arguments, BsonDocument::class.java)
        val options = arguments.filterIsInstance<CountOptions>().firstOrNull()
        val stages = stagesFor(overlay, call.session).toMutableList()
        stages += BsonDocument("\$match", render(call.filter))
        options?.skip?.takeIf { it > 0 }?.let { stages += BsonDocument("\$skip", BsonInt32(it)) }
        options?.limit?.takeIf { it > 0 }?.let { stages += BsonDocument("\$limit", BsonInt32(it)) }
        stages += BsonDocument("\$count", BsonString(COUNT_FIELD))
        val iterable = aggregate(call.session, stages, BsonDocument::class.java).allowDiskUse(true)
        options?.collation?.let(iterable::collation)
        options?.getMaxTime(TimeUnit.MILLISECONDS)?.takeIf { it > 0 }?.let { iterable.maxTime(it, TimeUnit.MILLISECONDS) }
        options?.comment?.let(iterable::comment)
        return iterable.first()?.get(COUNT_FIELD)?.asNumber()?.longValue() ?: 0
    }

    private fun estimatedDocumentCount(overlay: ReadModelOverlay, arguments: Array<out Any?>): Long {
        val options = arguments.filterIsInstance<EstimatedDocumentCountOptions>().firstOrNull()
        val countOptions = CountOptions()
        options?.getMaxTime(TimeUnit.MILLISECONDS)?.takeIf { it > 0 }?.let { countOptions.maxTime(it, TimeUnit.MILLISECONDS) }
        options?.comment?.let(countOptions::comment)
        return countDocuments(overlay, arrayOf(BsonDocument(), countOptions))
    }

    private fun distinct(overlay: ReadModelOverlay, arguments: Array<out Any?>): DistinctIterable<*> {
        val field = arguments.filterIsInstance<String>().first()
        val call = Call.of(arguments.filterNot { it is String }.toTypedArray(), Any::class.java)
        return MongoReadModelOverlays.proxy(DistinctIterable::class.java, OverlayDistinct(this, overlay, call, field))
    }

    private fun aggregate(overlay: ReadModelOverlay, arguments: Array<out Any?>): AggregateIterable<*> {
        val call = Call.of(arguments.filterNot { it is List<*> }.toTypedArray(), collection.documentClass)
        @Suppress("UNCHECKED_CAST")
        val pipeline = (arguments.firstOrNull { it is List<*> } as List<Bson>?).orEmpty()
        val stages = stagesFor(overlay, call.session) + pipeline.map(::render)
        return aggregate(call.session, stages, call.resultClass).allowDiskUse(true)
    }

    private fun watch(overlay: ReadModelOverlay, arguments: Array<out Any?>): ChangeStreamIterable<*> {
        val call = Call.of(arguments.filterNot { it is List<*> }.toTypedArray(), collection.documentClass)
        @Suppress("UNCHECKED_CAST")
        val pipeline = (arguments.firstOrNull { it is List<*> } as List<Bson>?).orEmpty()
        val name = collection.namespace.collectionName
        val watched = BsonArray(listOf(BsonString(name)) + overlay.layers.indices.map { BsonString(overlay.apply(name, it)) })
        val stages: List<Bson> = listOf(BsonDocument("\$match", BsonDocument("ns.coll", BsonDocument("\$in", watched)))) + pipeline
        return if (call.session == null) {
            database.watch(stages, call.resultClass)
        } else {
            database.watch(call.session, stages, call.resultClass)
        }
    }

    private fun tombstoneWatches(): List<OverlayTombstoneWatch> = sources.overlay.get().layers
        .mapNotNull { sources.tombstones.location(database, it) }
        .groupBy { it.databaseName }
        .map { (databaseName, collections) ->
            OverlayTombstoneWatch({ sources.databaseNamed.apply(databaseName) }, collections.toSet())
        }

    internal fun stagesFor(overlay: ReadModelOverlay, session: ClientSession?): List<BsonDocument> {
        val name = collection.namespace.collectionName
        val removed = overlay.layers.map { layer ->
            MongoOverlayPipeline.idsFor(sources.tombstones.removed(database, layer, name, sources.databaseNamed))
        }
        return MongoOverlayPipeline.stages(name, overlay, removed)
    }

    internal fun <T> aggregate(session: ClientSession?, stages: List<Bson>, resultClass: Class<T>): AggregateIterable<T> =
        if (session == null) collection.aggregate(stages, resultClass) else collection.aggregate(session, stages, resultClass)

    internal fun render(bson: Bson?): BsonDocument =
        bson?.toBsonDocument(collection.documentClass, collection.codecRegistry) ?: BsonDocument()

    internal fun decode(value: BsonValue, type: Class<*>): Any? {
        if (type.isInstance(value)) return value
        val reader = BsonDocumentReader(BsonDocument(VALUE_FIELD, value))
        if (type == Any::class.java) {
            return collection.codecRegistry.get(Document::class.java).decode(reader, DecoderContext.builder().build())[VALUE_FIELD]
        }
        reader.readStartDocument()
        reader.readName()
        return collection.codecRegistry.get(type).decode(reader, DecoderContext.builder().build())
    }

    /** The arguments a read was called with: its session, filter and result class. */
    internal class Call(val session: ClientSession?, val filter: Bson?, val resultClass: Class<*>) {
        companion object {
            fun of(arguments: Array<out Any?>, defaultResultClass: Class<*>) = Call(
                arguments.filterIsInstance<ClientSession>().firstOrNull(),
                arguments.filterIsInstance<Bson>().firstOrNull(),
                arguments.filterIsInstance<Class<*>>().firstOrNull() ?: defaultResultClass
            )
        }
    }

    internal companion object {
        const val COUNT_FIELD: String = "count"
        const val VALUE_FIELD: String = "value"

        // The driver's watch iterable owns a single cursor. Arc observations open the event-store streams separately.
        fun tombstoneWatches(collection: MongoCollection<*>): List<OverlayTombstoneWatch> =
            if (MongoReadModelOverlays.isWrapped(collection)) {
                (Proxy.getInvocationHandler(collection) as OverlayCollection).tombstoneWatches()
            } else {
                emptyList()
            }
    }
}

/** The options a find was given, applied to the aggregation it runs as. */
internal class OverlayFind(
    private val owner: OverlayCollection,
    private val overlay: ReadModelOverlay,
    private val call: OverlayCollection.Call
) : InvocationHandler, MongoReadModelOverlays.Wrapper {
    private val options = LinkedHashMap<String, Array<out Any?>>()

    override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
        MongoReadModelOverlays.objectMethod(proxy, method, args, "find")?.let { return it.value }
        if (FindIterable::class.java.isAssignableFrom(method.returnType)) {
            options[method.name] = args ?: emptyArray()
            return proxy
        }
        return MongoReadModelOverlays.invokeOn(aggregation(), AggregateIterable::class.java, method, args)
    }

    private fun aggregation(): MongoIterable<*> {
        val stages = owner.stagesFor(overlay, call.session).toMutableList()
        val filter = (options["filter"]?.firstOrNull() as Bson?) ?: call.filter
        stages += BsonDocument("\$match", owner.render(filter))
        (options["sort"]?.firstOrNull() as Bson?)?.let { stages += BsonDocument("\$sort", owner.render(it)) }
        (options["skip"]?.firstOrNull() as Int?)?.takeIf { it > 0 }?.let { stages += BsonDocument("\$skip", BsonInt32(it)) }
        (options["limit"]?.firstOrNull() as Int?)?.takeIf { it != 0 }?.let { stages += BsonDocument("\$limit", BsonInt32(kotlin.math.abs(it))) }
        (options["projection"]?.firstOrNull() as Bson?)?.let { projection ->
            owner.render(projection).takeIf { it.isNotEmpty() }?.let { stages += BsonDocument("\$project", it) }
        }
        val iterable = owner.aggregate(call.session, stages, call.resultClass).allowDiskUse(true)
        apply(iterable)
        return iterable
    }

    private fun apply(iterable: AggregateIterable<*>) {
        for ((name, arguments) in options) {
            when (name) {
                "batchSize" -> iterable.batchSize(arguments[0] as Int)
                "collation" -> iterable.collation(arguments[0] as com.mongodb.client.model.Collation?)
                "maxTime" -> iterable.maxTime(arguments[0] as Long, arguments[1] as TimeUnit)
                "comment" -> when (val comment = arguments[0]) {
                    is String -> iterable.comment(comment)
                    is BsonValue -> iterable.comment(comment)
                }
                "let" -> iterable.let(arguments[0] as Bson?)
                "allowDiskUse" -> (arguments[0] as Boolean?)?.let(iterable::allowDiskUse)
            }
        }
    }
}

/** The options a distinct was given, applied to the aggregation it runs as. */
internal class OverlayDistinct(
    private val owner: OverlayCollection,
    private val overlay: ReadModelOverlay,
    private val call: OverlayCollection.Call,
    private val field: String
) : InvocationHandler, MongoReadModelOverlays.Wrapper {
    private val options = LinkedHashMap<String, Array<out Any?>>()

    override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
        MongoReadModelOverlays.objectMethod(proxy, method, args, "distinct")?.let { return it.value }
        if (DistinctIterable::class.java.isAssignableFrom(method.returnType)) {
            options[method.name] = args ?: emptyArray()
            return proxy
        }
        return MongoReadModelOverlays.invokeOn(values(), MongoIterable::class.java, method, args)
    }

    private fun values(): MongoIterable<*> {
        val stages = owner.stagesFor(overlay, call.session).toMutableList()
        val filter = (options["filter"]?.firstOrNull() as Bson?) ?: call.filter
        stages += BsonDocument("\$match", owner.render(filter))
        stages += BsonDocument("\$unwind", BsonString("\$$field"))
        stages += BsonDocument("\$group", BsonDocument("_id", BsonString("\$$field")))
        val iterable = owner.aggregate(call.session, stages, BsonDocument::class.java).allowDiskUse(true)
        (options["batchSize"]?.firstOrNull() as Int?)?.let(iterable::batchSize)
        (options["collation"]?.firstOrNull() as com.mongodb.client.model.Collation?)?.let(iterable::collation)
        options["maxTime"]?.let { iterable.maxTime(it[0] as Long, it[1] as TimeUnit) }
        val resultClass = call.resultClass
        // $unwind drops a missing or null value, so every group has a value.
        return iterable.map { document -> owner.decode(document["_id"]!!, resultClass)!! }
    }
}
