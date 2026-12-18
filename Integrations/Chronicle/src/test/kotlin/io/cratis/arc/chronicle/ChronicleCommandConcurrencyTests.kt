// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.commands.CommandContext
import io.cratis.arc.commands.CommandExecutionOptions
import io.cratis.arc.commands.CommandHandler
import io.cratis.arc.commands.CommandHandlerRegistry
import io.cratis.arc.commands.CommandResponseValues
import io.cratis.arc.commands.ConcurrentCommandHandlerRegistry
import io.cratis.arc.commands.DefaultCommandPipeline
import io.cratis.arc.commands.ServiceResolver
import io.cratis.arc.chronicle.springboot.ChronicleArcAutoConfiguration
import io.cratis.arc.metadata.CommandDescriptor
import io.cratis.arc.metadata.CommandEventMetadata
import io.cratis.arc.results.ValidationResultReasons
import io.cratis.chronicle.IEventStore
import io.cratis.chronicle.eventSequences.AppendManyWithSchedulesResult
import io.cratis.chronicle.eventSequences.AppendOptions
import io.cratis.chronicle.eventSequences.AppendResult
import io.cratis.chronicle.eventSequences.EventForEventSourceId
import io.cratis.chronicle.eventSequences.EventSequenceNumber
import io.cratis.chronicle.eventSequences.IEventLog
import io.cratis.chronicle.eventSequences.ScheduledEvent
import io.cratis.chronicle.eventSequences.concurrency.ConcurrencyScope
import io.cratis.chronicle.eventSequences.concurrency.ConcurrencyViolation
import io.cratis.chronicle.events.EventType
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner

internal class ChronicleCommandConcurrencyTests {
    @ParameterizedTest
    @CsvSource("false, false", "false, true", "true, false", "true, true")
    fun `a competing write rejects the entire command result`(scheduled: Boolean, transactional: Boolean) = runBlocking {
        val eventLog = mockk<IEventLog>()
        val eventStore = eventStore(eventLog)
        coEvery { eventLog.getTailSequenceNumber(source) } returns EventSequenceNumber(3)
        coEvery { eventLog.append(source, event, any<AppendOptions>()) } coAnswers {
            appendResult(thirdArg<AppendOptions>().concurrencyScope)
        }
        coEvery { eventLog.appendMany(any<List<EventForEventSourceId>>(), any<Map<String, ConcurrencyScope>>(), any<UUID>()) } coAnswers {
            listOf(appendResult(secondArg<Map<String, ConcurrencyScope>>()[source]))
        }
        coEvery {
            eventLog.appendManyWithSchedules(any<List<EventForEventSourceId>>(), any<List<ScheduledEvent>>(), any<Map<String, ConcurrencyScope>>(), any<UUID>())
        } coAnswers {
            AppendManyWithSchedulesResult(listOf(appendResult(thirdArg<Map<String, ConcurrencyScope>>()[source])), emptyList())
        }
        val resolver = TenantEventStoreResolver { eventStore }
        val registry = ConcurrentCommandHandlerRegistry().also { it.register(WriteHandler) }
        val transaction = if (transactional) ChronicleCommandTransaction() else null
        val pipeline = DefaultCommandPipeline(
            registry,
            executionScopes = transaction?.let { listOf(ChronicleCommandExecutionScope(it)) }.orEmpty(),
            responseValueHandlers = listOf(
                ChronicleCommandResponseValueHandler(resolver, registry, transaction),
                EventsWithSchedulesCommandResponseValueHandler(resolver, transaction)
            )
        )
        val response = if (scheduled) withSchedule(listOf(EventForEventSourceId(source, event))) else event

        val result = pipeline.execute(Write(response), options())

        assertEquals(ValidationResultReasons.CONCURRENCY_VIOLATION, result.validationResults.singleOrNull()?.reason)
        assertEquals(source, result.validationResults.singleOrNull()?.reasonDetail)
        assertEquals(mapOf("expectedSequenceNumber" to 3L, "actualSequenceNumber" to 4L), result.validationResults.singleOrNull()?.state)
    }

    @ParameterizedTest
    @CsvSource("false, false", "false, true", "true, false", "true, true")
    fun `an explicit scope wins regardless of enrollment order`(scheduled: Boolean, explicitFirst: Boolean) = runBlocking {
        val eventLog = mockk<IEventLog>()
        val eventStore = eventStore(eventLog)
        val resolver = TenantEventStoreResolver { eventStore }
        val registry = ConcurrentCommandHandlerRegistry().also { it.register(WriteHandler) }
        val transaction = ChronicleCommandTransaction()
        val pipeline = DefaultCommandPipeline(
            registry,
            executionScopes = listOf(ChronicleCommandExecutionScope(transaction)),
            responseValueHandlers = listOf(
                ChronicleCommandResponseValueHandler(resolver, registry, transaction),
                EventsWithConcurrencyScopesCommandResponseValueHandler(resolver, transaction),
                EventsWithSchedulesCommandResponseValueHandler(resolver, transaction),
            ),
        )
        val scopedEvent = ItemAdded(2)
        val scope = ConcurrencyScope(EventSequenceNumber(4), eventSourceId = true)
        val explicit = eventsWithConcurrencyScopes {
            event(source, scopedEvent)
            concurrencyScope(source, scope)
        }
        val implicit = if (scheduled) withSchedule(listOf(EventForEventSourceId(source, event))) else event
        val response = if (explicitFirst) CommandResponseValues.of(explicit, implicit) else CommandResponseValues.of(implicit, explicit)
        val expected = if (explicitFirst) listOf(scopedEvent, event) else listOf(event, scopedEvent)
        val scopes = mapOf(source to scope)
        coEvery { eventLog.getTailSequenceNumber(source) } returns EventSequenceNumber(3)
        if (scheduled) {
            coEvery {
                eventLog.appendManyWithSchedules(
                    match<List<EventForEventSourceId>> { entries -> entries.map { it.event } == expected },
                    match<List<ScheduledEvent>> { it.singleOrNull()?.key == "expiry" },
                    scopes,
                    any<UUID>(),
                )
            } returns AppendManyWithSchedulesResult(List(2) { appendResult(scope) }, emptyList())
        } else {
            coEvery {
                eventLog.appendMany(
                    match<List<EventForEventSourceId>> { entries -> entries.map { it.event } == expected },
                    scopes,
                    any<UUID>(),
                )
            } returns List(2) { appendResult(scope) }
        }

        val result = pipeline.execute(Write(response), options())

        assertTrue(result.isSuccess) { result.exceptionMessages.joinToString() }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `a Spring strategy applies independently to each append route`(scheduled: Boolean) {
        val events = listOf(EventForEventSourceId(source, event), EventForEventSourceId("inventory-2", event, eventStreamId = "restock"))
        val eventLog = mockk<IEventLog>()
        val eventStore = eventStore(eventLog)
        val expectedScopes = mapOf(
            source to ConcurrencyScope(EventSequenceNumber(1), eventStreamId = "sales"),
            "inventory-2" to ConcurrencyScope(EventSequenceNumber(2), eventStreamId = "restock")
        )
        val strategy = ConcurrencyScopeStrategy { _, log, id, entries ->
            check(log === eventLog)
            val expected = expectedScopes.getValue(id)
            expected.copy(eventStreamId = entries.single().eventStreamId)
        }
        val scopes = mutableListOf<Map<String, ConcurrencyScope>>()
        coEvery { eventLog.appendMany(any<List<EventForEventSourceId>>(), capture(scopes), any<UUID>()) } answers {
            List(events.size) { appendResult(null) }
        }
        coEvery { eventLog.appendManyWithSchedules(any<List<EventForEventSourceId>>(), any<List<ScheduledEvent>>(), capture(scopes), any<UUID>()) } answers {
            AppendManyWithSchedulesResult(List(events.size) { appendResult(null) }, emptyList())
        }
        val registry = ConcurrentCommandHandlerRegistry().also { it.register(WriteHandler) }

        ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ChronicleArcAutoConfiguration::class.java))
            .withBean(TenantEventStoreResolver::class.java, { TenantEventStoreResolver { eventStore } })
            .withBean(CommandHandlerRegistry::class.java, { registry })
            .withBean(ConcurrencyScopeStrategy::class.java, { strategy })
            .run { host ->
                val pipeline = DefaultCommandPipeline(
                    registry,
                    executionScopes = listOf(host.getBean(ChronicleCommandExecutionScope::class.java)),
                    responseValueHandlers = listOf(
                        host.getBean(ChronicleCommandResponseValueHandler::class.java),
                        host.getBean(EventsWithSchedulesCommandResponseValueHandler::class.java)
                    )
                )
                val result = runBlocking { pipeline.execute(Write(if (scheduled) withSchedule(events) else events), options()) }
                assertTrue(result.isSuccess) { result.exceptionMessages.joinToString() }
            }

        assertEquals(listOf(expectedScopes), scopes)
    }

    private fun eventStore(log: IEventLog): IEventStore = mockk<IEventStore>().also { store ->
        every { store.namespace } returns "default"
        every { store.eventLog } returns log
    }

    private fun options() = CommandExecutionOptions(UUID.randomUUID(), ArcPrincipal.anonymous(), Services)

    private fun withSchedule(events: List<EventForEventSourceId>): EventsWithSchedules = EventsWithSchedules.of(
        events,
        listOf(ScheduledEvent("expiry", Instant.parse("2026-12-15T10:00:00Z"), EventForEventSourceId("other", event)))
    )

    private fun appendResult(scope: ConcurrencyScope?): AppendResult {
        val actual = EventSequenceNumber(4)
        val violation = scope?.takeIf { it.eventSourceId && it.sequenceNumber != actual }
            ?.let { ConcurrencyViolation(source, it.sequenceNumber, actual) }
        return AppendResult(actual, emptyList(), emptyList(), violation == null, violation)
    }

    private data class Write(val response: Any)

    private object WriteHandler : CommandHandler {
        override val commandType: Class<*> = Write::class.java
        override val metadata = CommandDescriptor.withEventMetadata(
            commandType.simpleName, commandType.name, CommandEventMetadata(null, eventStreamId = "sales")
        )
        override fun resolveCommandKey(command: Any): Any = source
        override suspend fun invoke(context: CommandContext): Any = (context.command as Write).response
    }

    @EventType
    private data class ItemAdded(val count: Int)

    private object Services : ServiceResolver {
        override fun <T : Any> resolve(type: Class<T>): T? = null
    }

    private companion object {
        const val source = "inventory-1"
        val event = ItemAdded(1)
    }
}
