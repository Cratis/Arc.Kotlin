// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle

import io.cratis.arc.commands.CommandContext
import io.cratis.arc.commands.CommandResponseValueHandler
import io.cratis.arc.results.CommandResult
import io.cratis.arc.results.ValidationResult
import io.cratis.arc.results.ValidationResultReasons
import io.cratis.arc.results.ValidationResultSeverity
import io.cratis.chronicle.IEventStore
import io.cratis.chronicle.events.EventType
import kotlinx.coroutines.CancellationException

/**
 * Appends [EventsWithSchedules] as one atomic Chronicle batch: the events now and the schedules with them, so they exist
 * together or not at all. A command running in a rehearsal appends to the rehearsal's event store, through [rehearsals].
 */
public class EventsWithSchedulesCommandResponseValueHandler(
    private val eventStoreResolver: TenantEventStoreResolver,
    private val transactions: ChronicleCommandTransaction?,
    private val rehearsals: ChronicleRehearsals,
    concurrencyScopeStrategy: ConcurrencyScopeStrategy
) : CommandResponseValueHandler {
    private val concurrencyScopes = CommandConcurrencyScopeBuilder(concurrencyScopeStrategy)

    /** Creates a handler with the default optimistic concurrency strategy. */
    @JvmOverloads
    public constructor(
        eventStoreResolver: TenantEventStoreResolver,
        transactions: ChronicleCommandTransaction? = null,
        rehearsals: ChronicleRehearsals = ChronicleRehearsals()
    ) : this(eventStoreResolver, transactions, rehearsals, OptimisticCommandConcurrencyScopeStrategy)

    override fun canHandle(context: CommandContext, value: Any): Boolean = value is EventsWithSchedules

    override suspend fun handle(context: CommandContext, value: Any): CommandResult<*> {
        refuseKeyedEvent(context, value)?.let { return it }
        val response = value as EventsWithSchedules
        if (response.events.isEmpty()) return noEvents(context)
        val scheduled = response.schedules.map { it.event }
        if ((response.events + scheduled).any { event ->
                !event.eventSourceId.isValidEventSourceId() ||
                    !event.event.javaClass.isAnnotationPresent(EventType::class.java)
            } || response.schedules.any { it.key.isBlank() } ||
            response.schedules.map { it.key }.toSet().size != response.schedules.size
        ) {
            return invalidResponse(context)
        }
        val eventStore = resolveEventStore(context) ?: return eventStoreUnavailable(context)
        val eventLog = eventStore.eventLog
        val scopes = concurrencyScopes.build(context, eventLog, response.events)
        if (transactions != null) {
            transactions.enrollWithImplicitScopes(context, eventStore, response.events, scopes, response.schedules)
            return CommandResult.success(context.correlationId)
        }
        val result = eventLog.appendManyWithSchedules(
            context.withChronicleCausation(response.events),
            response.schedules.map { it.copy(event = context.withChronicleCausation(listOf(it.event)).single()) },
            scopes,
            context.correlationId
        )
        return scheduledAppendToCommandResult(context, result, response.events.size)
    }

    private suspend fun resolveEventStore(context: CommandContext): IEventStore? = try {
        resolveRehearsalEventStore(eventStoreResolver, rehearsals, context.tenantNamespace, context.rehearsal, currentBranch())
    } catch (exception: CancellationException) {
        throw exception
    } catch (_: Exception) {
        null
    }

    private fun noEvents(context: CommandContext): CommandResult<*> = CommandResult.invalid(
        context.correlationId,
        listOf(
            ValidationResult(
                ValidationResultSeverity.Error,
                "A command that schedules an event must also append one; use scheduleAppend on the event log to schedule alone.",
                members = listOf("events"),
                reason = ValidationResultReasons.RULE,
                reasonDetail = "events"
            )
        )
    )

    private fun eventStoreUnavailable(context: CommandContext): CommandResult<*> = CommandResult.invalid(
        context.correlationId,
        listOf(
            ValidationResult(
                ValidationResultSeverity.Error,
                "A Chronicle event store is unavailable for the command tenant namespace.",
                members = listOf("tenantNamespace"),
                reason = ValidationResultReasons.DEPENDENCY_UNAVAILABLE,
                reasonDetail = context.tenantNamespace
            )
        )
    )

    private fun invalidResponse(context: CommandContext): CommandResult<*> = CommandResult.invalid(
        context.correlationId,
        listOf(
            ValidationResult(
                ValidationResultSeverity.Error,
                "Every event and scheduled event requires a safe event-source identifier and a Chronicle @EventType value, " +
                    "and every schedule a distinct key.",
                members = listOf("events"),
                reason = ValidationResultReasons.RULE,
                reasonDetail = "events"
            )
        )
    )

    private fun String.isValidEventSourceId(): Boolean = isNotBlank() && none(Char::isISOControl)
}
