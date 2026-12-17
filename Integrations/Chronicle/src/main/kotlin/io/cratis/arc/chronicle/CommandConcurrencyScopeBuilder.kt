// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle

import io.cratis.arc.commands.CommandContext
import io.cratis.chronicle.eventSequences.EventForEventSourceId
import io.cratis.chronicle.eventSequences.IEventLog
import io.cratis.chronicle.eventSequences.concurrency.ConcurrencyScope

internal class CommandConcurrencyScopeBuilder(private val strategy: ConcurrencyScopeStrategy) {
    suspend fun build(
        context: CommandContext,
        eventLog: IEventLog,
        events: List<EventForEventSourceId>
    ): Map<String, ConcurrencyScope> = buildMap {
        for ((source, entries) in events.groupBy(EventForEventSourceId::eventSourceId)) {
            val routed = entries.map { context.withChronicleEventDefaults(it) }
            strategy.resolve(context, eventLog, source, routed)?.let { put(source, it) }
        }
    }
}

internal object OptimisticCommandConcurrencyScopeStrategy : ConcurrencyScopeStrategy {
    override suspend fun resolve(
        context: CommandContext,
        eventLog: IEventLog,
        eventSourceId: String,
        events: List<EventForEventSourceId>
    ): ConcurrencyScope? {
        // Chronicle reads the narrowed tail itself when a definition supplies concurrency dimensions.
        if (events.any { it.eventSource != null }) return null
        val tail = eventLog.getTailSequenceNumber(eventSourceId)
        // Like Chronicle .NET's default strategy, leave the first append unchecked.
        return if (tail.isActualValue) ConcurrencyScope(tail, eventSourceId = true) else null
    }
}
