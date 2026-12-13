// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle

import io.cratis.arc.queries.InterceptReadModel
import io.cratis.arc.queries.QueryContext
import io.cratis.chronicle.IEventStore
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import kotlinx.coroutines.CoroutineScope

/**
 * Releases compliance-protected values for Chronicle read models before Arc serves them, through the event store of the
 * query's rehearsal.
 */
public class ChronicleReadModelInterceptor @JvmOverloads constructor(
    readModelTypes: Iterable<Class<*>>,
    private val eventStoreResolver: TenantEventStoreResolver,
    private val coroutineScope: CoroutineScope,
    private val rehearsals: ChronicleRehearsals = ChronicleRehearsals()
) : InterceptReadModel<Any> {
    private val types: Set<Class<*>> = java.util.Collections.unmodifiableSet(LinkedHashSet(readModelTypes.toList()))

    /** Creates an interceptor backed by one tenant-safe event store. */
    public constructor(
        readModelTypes: Iterable<Class<*>>,
        eventStore: IEventStore,
        coroutineScope: CoroutineScope
    ) : this(readModelTypes, tenantEventStoreResolver(eventStore), coroutineScope)

    override fun readModelType(): Class<Any> = Any::class.java

    override fun intercept(readModel: Any, context: QueryContext): CompletionStage<Any> {
        if (readModel.javaClass !in types) return CompletableFuture.completedFuture(readModel)
        val branch = branchOnCurrentThread()
        return coroutineScope.asCompletionStage {
            val eventStore = resolveRehearsalEventStore(eventStoreResolver, rehearsals, context.tenantNamespace, context.rehearsal, branch)
                ?: throw IllegalStateException("A Chronicle event store is unavailable for the query tenant namespace.")
            eventStore.readModels.release(readModel)
        }
    }
}
