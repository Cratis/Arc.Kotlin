// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle

import io.cratis.arc.commands.CommandContext
import io.cratis.chronicle.eventSequences.EventForEventSourceId
import io.cratis.chronicle.eventSequences.IEventLog
import io.cratis.chronicle.eventSequences.concurrency.ConcurrencyScope

/**
 * Resolves the concurrency scope for each event source a command appends to. In Spring Boot, register a bean of this type
 * to replace the default optimistic strategy. Responses carrying exact scopes bypass this strategy.
 */
public fun interface ConcurrencyScopeStrategy {
    /**
     * Resolves the expectation for [eventSourceId] in [eventLog], already selected for the command's tenant and rehearsal.
     * [events] contains only the events appended now to this source, with command routing defaults applied; scheduled
     * events do not participate. Return `null` to let Chronicle apply its own routing rules, or [ConcurrencyScope.none]
     * to explicitly opt out of a concurrency check for this source.
     */
    public suspend fun resolve(
        context: CommandContext,
        eventLog: IEventLog,
        eventSourceId: String,
        events: List<EventForEventSourceId>
    ): ConcurrencyScope?
}
