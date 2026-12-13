// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springdata.mongodb.overlays

import com.mongodb.client.MongoCollection
import com.mongodb.client.MongoDatabase
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlay
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlays
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.function.Function
import java.util.function.Supplier
import org.springframework.data.mongodb.MongoDatabaseFactory

/**
 * Makes MongoDB reads in a rehearsal or branch see the read models of the rehearsal or branch on top of production's.
 *
 * The wrapped factory, database or collection reads [ReadModelOverlays.current] whenever a read starts. In production
 * it reads as before. Otherwise finds, counts, distinct values and aggregations run as one aggregation over the
 * overlaid collection (see [MongoOverlayPipeline]), and change streams watch the collections of every layer. Writes
 * always go to production's collections: Chronicle writes the read models of a rehearsal or branch itself.
 *
 * Spring Data MongoDB templates and repositories built on a wrapped factory are overlaid, including derived and
 * annotated queries, paging and counts. The Arc Spring Data MongoDB auto-configuration wraps every
 * [MongoDatabaseFactory] bean; wrap a factory or database the application creates itself, such as one per tenant,
 * with [wrap].
 *
 * Index hints apply to production's collection and are left out of overlaid reads. A change stream does not watch the
 * tombstones of the layers, which live in an event store database, so removing an instance a layer only saw through
 * from production is not observed until another change in the watched collections.
 */
public object MongoReadModelOverlays {
    /**
     * Wraps [factory] so its databases read through the overlay of the current work.
     *
     * @param factory The factory to wrap; a factory that is already wrapped is returned as it is.
     * @param tombstones Where the instances a rehearsal or branch removed are recorded.
     */
    @JvmStatic
    @JvmOverloads
    public fun wrap(
        factory: MongoDatabaseFactory,
        tombstones: MongoReadModelTombstones = ChronicleMongoReadModelTombstones()
    ): MongoDatabaseFactory = wrapFactory(factory, tombstones, Supplier { ReadModelOverlays.current() })

    /**
     * Wraps [database] so its collections read through the overlay of the current work.
     *
     * @param database The database to wrap; a database that is already wrapped is returned as it is.
     * @param databaseNamed Opens another database on the same client, where the tombstones of a layer are kept.
     * @param tombstones Where the instances a rehearsal or branch removed are recorded.
     */
    @JvmStatic
    @JvmOverloads
    public fun wrap(
        database: MongoDatabase,
        databaseNamed: Function<String, MongoDatabase>,
        tombstones: MongoReadModelTombstones = ChronicleMongoReadModelTombstones()
    ): MongoDatabase = wrapDatabase(database, OverlaySources(databaseNamed, tombstones, Supplier { ReadModelOverlays.current() }))

    /** Whether [instance] reads through read model overlays. */
    @JvmStatic
    public fun isWrapped(instance: Any): Boolean = Proxy.isProxyClass(instance.javaClass) && Proxy.getInvocationHandler(instance) is Wrapper

    internal fun wrapFactory(
        factory: MongoDatabaseFactory,
        tombstones: MongoReadModelTombstones,
        overlay: Supplier<ReadModelOverlay>
    ): MongoDatabaseFactory {
        if (isWrapped(factory)) return factory
        return proxy(MongoDatabaseFactory::class.java, FactoryHandler(factory, tombstones, overlay))
    }

    internal fun wrapDatabase(database: MongoDatabase, sources: OverlaySources): MongoDatabase {
        if (isWrapped(database)) return database
        return proxy(MongoDatabase::class.java, DatabaseHandler(database, sources))
    }

    @Suppress("UNCHECKED_CAST")
    internal fun <T> proxy(type: Class<T>, handler: InvocationHandler): T =
        Proxy.newProxyInstance(type.classLoader, arrayOf(type), handler) as T

    internal fun call(target: Any, method: Method, args: Array<out Any?>?): Any? = try {
        method.invoke(target, *(args ?: emptyArray()))
    } catch (exception: InvocationTargetException) {
        throw exception.targetException
    }

    /**
     * Invokes [method], declared by the interface a proxy was made for, on [target], an instance of [type]: by the method
     * itself when the target implements its interface, otherwise by the method of [type] with the same signature.
     */
    internal fun invokeOn(target: Any, type: Class<*>, method: Method, args: Array<out Any?>?): Any? {
        val resolved = if (method.declaringClass.isInstance(target)) method else type.getMethod(method.name, *method.parameterTypes)
        return call(target, resolved, args)
    }

    /** Marks the handlers of wrapped instances. */
    internal interface Wrapper

    internal class OverlaySources(
        val databaseNamed: Function<String, MongoDatabase>,
        val tombstones: MongoReadModelTombstones,
        val overlay: Supplier<ReadModelOverlay>
    )

    private class FactoryHandler(
        private val factory: MongoDatabaseFactory,
        private val tombstones: MongoReadModelTombstones,
        private val overlay: Supplier<ReadModelOverlay>
    ) : InvocationHandler, Wrapper {
        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            objectMethod(proxy, method, args, factory)?.let { return it.value }
            val result = call(factory, method, args)
            return when (result) {
                is MongoDatabase -> wrapDatabase(result, OverlaySources(Function { factory.getMongoDatabase(it) }, tombstones, overlay))
                is MongoDatabaseFactory -> wrapFactory(result, tombstones, overlay)
                else -> result
            }
        }
    }

    private class DatabaseHandler(
        private val database: MongoDatabase,
        private val sources: OverlaySources
    ) : InvocationHandler, Wrapper {
        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            objectMethod(proxy, method, args, database)?.let { return it.value }
            return when (val result = call(database, method, args)) {
                is MongoCollection<*> -> proxy(MongoCollection::class.java, OverlayCollection(result, database, sources))
                is MongoDatabase -> wrapDatabase(result, sources)
                else -> result
            }
        }
    }

    internal class ObjectMethodResult(val value: Any?)

    internal fun objectMethod(proxy: Any, method: Method, args: Array<out Any?>?, target: Any): ObjectMethodResult? =
        when (method.name) {
            "equals" -> if (method.parameterCount == 1) ObjectMethodResult(proxy === args?.get(0)) else null
            "hashCode" -> if (method.parameterCount == 0) ObjectMethodResult(System.identityHashCode(proxy)) else null
            "toString" -> if (method.parameterCount == 0) ObjectMethodResult("read model overlay over $target") else null
            else -> null
        }
}
