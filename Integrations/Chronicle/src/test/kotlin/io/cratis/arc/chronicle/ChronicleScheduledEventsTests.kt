// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle

import io.cratis.arc.artifacts.Command
import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.chronicle.springboot.ChronicleArcAutoConfiguration
import io.cratis.arc.commands.CommandContext
import io.cratis.arc.commands.CommandExecutionOptions
import io.cratis.arc.commands.CommandHandler
import io.cratis.arc.commands.CommandHandlerRegistry
import io.cratis.arc.commands.CommandPipeline
import io.cratis.arc.commands.CommandResponseValues
import io.cratis.arc.commands.ConcurrentCommandHandlerRegistry
import io.cratis.arc.commands.DefaultCommandPipeline
import io.cratis.arc.commands.ServiceResolver
import io.cratis.arc.metadata.CommandDescriptor
import io.cratis.arc.springboot.ArcAutoConfiguration
import io.cratis.chronicle.IEventStore
import io.cratis.chronicle.eventSequences.AppendError
import io.cratis.chronicle.eventSequences.AppendManyWithSchedulesResult
import io.cratis.chronicle.eventSequences.AppendResult
import io.cratis.chronicle.eventSequences.EventForEventSourceId
import io.cratis.chronicle.eventSequences.EventSequenceNumber
import io.cratis.chronicle.eventSequences.IEventLog
import io.cratis.chronicle.eventSequences.ScheduleAppendResult
import io.cratis.chronicle.eventSequences.ScheduleAppendStatus
import io.cratis.chronicle.eventSequences.ScheduledEvent
import io.cratis.chronicle.eventSequences.concurrency.ConcurrencyScope
import io.cratis.chronicle.events.EventType
import io.mockk.Called
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner

internal class ChronicleScheduledEventsTests {
    private val due = Instant.parse("2026-12-15T10:00:00Z")

    private fun granted(key: String = "vessel-1") = EventForEventSourceId(key, TrialGranted(14))
    private fun expiry(key: String = "trial:vessel-1", source: String = "vessel-1") =
        ScheduledEvent(key, due, EventForEventSourceId(source, TrialExpired("later")))

    private fun committed() = AppendManyWithSchedulesResult(
        listOf(AppendResult(EventSequenceNumber(1), emptyList(), emptyList(), true, null)),
        listOf(ScheduleAppendResult(ScheduleAppendStatus.SCHEDULED, 1, emptyList()))
    )

    private fun refused(vararg errors: String) = AppendManyWithSchedulesResult(
        listOf(AppendResult(EventSequenceNumber.unavailable, emptyList(), errors.map(::AppendError), false, null)),
        emptyList()
    )

    @Test
    fun `a command commits its events and its schedule in one append`() = runBlocking {
        val command = TestCommand("vessel-1", EventsWithSchedules.of(listOf(granted()), listOf(expiry())))
        val fixture = fixture(command)
        val events = slot<List<EventForEventSourceId>>()
        val schedules = slot<List<ScheduledEvent>>()
        coEvery { fixture.eventLog.appendManyWithSchedules(capture(events), capture(schedules), any<Map<String, ConcurrencyScope>>(), any<UUID>()) } returns committed()

        val result = fixture.pipeline.execute(command, fixture.options())

        assertTrue(result.isSuccess)
        assertEquals(1, events.captured.size)
        assertEquals(listOf("trial:vessel-1"), schedules.captured.map { it.key })
        assertEquals(due, schedules.captured.single().due)
        assertEquals("vessel-1", schedules.captured.single().event.eventSourceId)
        coVerify(exactly = 0) { fixture.eventLog.appendMany(any<List<EventForEventSourceId>>(), any<Map<String, ConcurrencyScope>>(), any<UUID>()) }
    }

    @Test
    fun `a schedule enrolled twice under one key keeps the last`() = runBlocking {
        val first = TestCommand("vessel-1", EventsWithSchedules.of(listOf(granted()), listOf(expiry())))
        val fixture = fixture(first)
        val schedules = slot<List<ScheduledEvent>>()
        coEvery { fixture.eventLog.appendManyWithSchedules(any<List<EventForEventSourceId>>(), capture(schedules), any<Map<String, ConcurrencyScope>>(), any<UUID>()) } returns committed()

        fixture.pipeline.execute(first, fixture.options())

        assertEquals(1, schedules.captured.size)
    }

    @Test
    fun `a refused schedule rejects the command and says why`() = runBlocking {
        val command = TestCommand("vessel-1", EventsWithSchedules.of(listOf(granted()), listOf(expiry())))
        val fixture = fixture(command)
        coEvery { fixture.eventLog.appendManyWithSchedules(any<List<EventForEventSourceId>>(), any<List<ScheduledEvent>>(), any<Map<String, ConcurrencyScope>>(), any<UUID>()) } returns
            refused("SchedulesRefused", "Scheduled append: invalid")

        val result = fixture.pipeline.execute(command, fixture.options())

        assertFalse(result.isSuccess)
        assertEquals("schedulesRefused", result.validationResults.single().reason)
    }

    @Test
    fun `a key being delivered is told apart so a client may retry`() = runBlocking {
        val command = TestCommand("vessel-1", EventsWithSchedules.of(listOf(granted()), listOf(expiry())))
        val fixture = fixture(command)
        coEvery { fixture.eventLog.appendManyWithSchedules(any<List<EventForEventSourceId>>(), any<List<ScheduledEvent>>(), any<Map<String, ConcurrencyScope>>(), any<UUID>()) } returns
            refused("SchedulesDelivering")

        val result = fixture.pipeline.execute(command, fixture.options())

        assertFalse(result.isSuccess)
        assertEquals("schedulesDelivering", result.validationResults.single().reason)
    }

    @Test
    fun `a schedule without events is refused and nothing is sent`() = runBlocking {
        val command = TestCommand("vessel-1", EventsWithSchedules.of(emptyList(), listOf(expiry())))
        val fixture = fixture(command)

        val result = fixture.pipeline.execute(command, fixture.options())

        assertFalse(result.isSuccess)
        coVerify(exactly = 0) { fixture.eventLog.appendManyWithSchedules(any<List<EventForEventSourceId>>(), any<List<ScheduledEvent>>(), any<Map<String, ConcurrencyScope>>(), any<UUID>()) }
    }

    @Test
    fun `a key twice in one command is refused and nothing is sent`() = runBlocking {
        val command = TestCommand("vessel-1", EventsWithSchedules.of(listOf(granted()), listOf(expiry(), expiry())))
        val fixture = fixture(command)

        val result = fixture.pipeline.execute(command, fixture.options())

        assertFalse(result.isSuccess)
        coVerify(exactly = 0) { fixture.eventLog.appendManyWithSchedules(any<List<EventForEventSourceId>>(), any<List<ScheduledEvent>>(), any<Map<String, ConcurrencyScope>>(), any<UUID>()) }
    }

    @ParameterizedTest
    @EnumSource(KeyedReturn::class)
    fun `a keyed event fails the command without writing events or schedules`(shape: KeyedReturn) = runBlocking {
        val keyed = granted().copy(idempotencyKey = "request-1")
        val unkeyedSchedule = EventsWithSchedules.of(listOf(granted()), listOf(expiry()))
        val response = when (shape) {
            KeyedReturn.Single -> keyed
            KeyedReturn.MixedList -> listOf(TrialGranted(14), keyed)
            KeyedReturn.ScopedBatch -> EventsWithConcurrencyScopes.builder()
                .event(keyed).expectedSequenceNumber(keyed.eventSourceId, 0).build()
            KeyedReturn.SchedulingBatch -> EventsWithSchedules.of(listOf(keyed), listOf(expiry()))
            KeyedReturn.ScheduledEvent -> EventsWithSchedules.of(listOf(granted()), listOf(expiry().copy(event = keyed)))
            KeyedReturn.Aggregate -> CommandResponseValues.of(unkeyedSchedule, keyed)
            KeyedReturn.Pair -> unkeyedSchedule to keyed
            KeyedReturn.Triple -> Triple(unkeyedSchedule, "client response", keyed)
        }
        val command = TestCommand("vessel-1", response)
        val fixture = fixture(command, transactional = false)

        val result = fixture.pipeline.execute(command, fixture.options())

        assertFalse(result.isSuccess)
        assertTrue(result.hasExceptions)
        coVerify { fixture.eventLog wasNot Called }
    }

    @Test
    fun `Spring rejects a keyed return before resolving a store to stage an earlier schedule`() {
        val resolver = mockk<TenantEventStoreResolver>()
        val response = CommandResponseValues.of(
            EventsWithSchedules.of(listOf(granted()), listOf(expiry())),
            granted().copy(idempotencyKey = "request-1")
        )
        val command = TestCommand("vessel-1", response)
        val registry = ConcurrentCommandHandlerRegistry().also { it.register(TestCommandHandler(command)) }
        ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ArcAutoConfiguration::class.java, ChronicleArcAutoConfiguration::class.java))
            .withBean(CommandHandlerRegistry::class.java, { registry })
            .withBean(TenantEventStoreResolver::class.java, { resolver })
            .run { context ->
                val pipeline = context.getBean(CommandPipeline::class.java)
                val principal = ArcPrincipal(name = "caller", isAuthenticated = true)
                val options = CommandExecutionOptions(UUID.randomUUID(), principal, EmptyServiceResolver)

                val result = runBlocking { pipeline.execute(command, options) }

                assertTrue(result.isAuthorized)
                assertFalse(result.isSuccess)
                assertTrue(result.hasExceptions)
                io.mockk.verify(exactly = 0) { resolver.resolve(any()) }
            }
    }

    enum class KeyedReturn {
        Single, MixedList, ScopedBatch, SchedulingBatch, ScheduledEvent, Aggregate, Pair, Triple
    }

    private fun fixture(command: TestCommand, transactional: Boolean = true): Fixture {
        val eventLog = mockk<IEventLog>()
        val eventStore = mockk<IEventStore>()
        every { eventStore.namespace } returns "default"
        every { eventStore.eventLog } returns eventLog
        val registry = ConcurrentCommandHandlerRegistry().also { it.register(TestCommandHandler(command)) }
        val transactions = if (transactional) ChronicleCommandTransaction() else null
        val resolver = tenantEventStoreResolver(eventStore)
        val pipeline = DefaultCommandPipeline(
            registry,
            executionScopes = listOfNotNull(transactions?.let(::ChronicleCommandExecutionScope)),
            responseValueHandlers = listOf(
                EventsWithSchedulesCommandResponseValueHandler(resolver, transactions),
                EventsWithConcurrencyScopesCommandResponseValueHandler(resolver, transactions),
                ChronicleCommandResponseValueHandler(resolver, registry, transactions)
            ),
            responsePreflights = listOf(ChronicleCommandResponsePreflight())
        )
        return Fixture(eventLog, pipeline)
    }

    private class Fixture(val eventLog: IEventLog, val pipeline: DefaultCommandPipeline) {
        val correlationId: UUID = UUID.randomUUID()
        fun options(): CommandExecutionOptions = CommandExecutionOptions(
            correlationId,
            ArcPrincipal.anonymous(),
            EmptyServiceResolver,
            tenantId = null,
            tenantNamespace = null
        )
    }

    private class TestCommandHandler(private val command: TestCommand) : CommandHandler {
        override val commandType: Class<*> = command.javaClass
        override val metadata: CommandDescriptor = CommandDescriptor(commandType.simpleName, commandType.name)

        override fun resolveCommandKey(command: Any): Any = (command as TestCommand).key

        override suspend fun invoke(context: CommandContext): Any = (context.command as TestCommand).response
    }

    @Command
    private data class TestCommand(val key: String, val response: Any)

    @EventType
    private data class TrialGranted(val days: Int)

    @EventType
    private data class TrialExpired(val endsAt: String)

    private data object EmptyServiceResolver : ServiceResolver {
        override fun <T : Any> resolve(type: Class<T>): T? = null
    }
}
