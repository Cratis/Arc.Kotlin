// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle

import io.cratis.arc.commands.CommandContext
import io.cratis.arc.commands.CommandResponsePreflight
import io.cratis.arc.results.CommandResult
import io.cratis.chronicle.eventSequences.EventForEventSourceId

/** Rejects idempotency keys on events in a command response before Chronicle handles any of its values. */
public class ChronicleCommandResponsePreflight : CommandResponsePreflight {
    override fun refusal(context: CommandContext, values: List<Any>): String? =
        KEYED_EVENT_REFUSAL.takeIf { values.any(::hasKeyedEvent) }
}

internal fun refuseKeyedEvent(context: CommandContext, value: Any): CommandResult<*>? =
    if (hasKeyedEvent(value)) CommandResult.error(context.correlationId, KEYED_EVENT_REFUSAL) else null

private const val KEYED_EVENT_REFUSAL = "Idempotency keys cannot be used on an event a command returns."

private fun hasKeyedEvent(value: Any): Boolean = when (value) {
    is EventsWithConcurrencyScopes -> value.events.any(::isKeyedEvent)
    is EventsWithSchedules -> value.events.any(::isKeyedEvent) || value.schedules.any { isKeyedEvent(it.event) }
    is Collection<*> -> value.any(::isKeyedEvent)
    is Array<*> -> value.any(::isKeyedEvent)
    else -> isKeyedEvent(value)
}

private fun isKeyedEvent(value: Any?): Boolean = value is EventForEventSourceId && value.idempotencyKey != null
