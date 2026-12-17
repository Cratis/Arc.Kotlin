// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle

import io.cratis.arc.artifacts.Command
import io.cratis.arc.auditing.Audit
import io.cratis.arc.auditing.AuditAction
import io.cratis.arc.auditing.AuditRecord
import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.chronicle.auditing.ChronicleAudit
import io.cratis.arc.chronicle.auditing.RehearsalSelectionRefused
import io.cratis.arc.commands.CommandContext
import io.cratis.arc.commands.CommandExecutionOptions
import io.cratis.arc.commands.CommandHandler
import io.cratis.arc.commands.ConcurrentCommandHandlerRegistry
import io.cratis.arc.commands.DefaultCommandPipeline
import io.cratis.arc.commands.ServiceResolver
import io.cratis.arc.metadata.CommandDescriptor
import io.cratis.arc.rehearsals.RehearsalContext
import io.cratis.arc.rehearsals.RehearsalTrust
import io.cratis.arc.rehearsals.Rehearsals
import io.cratis.arc.rehearsals.currentRehearsal
import io.cratis.arc.rehearsals.rehearsal
import io.cratis.arc.rehearsals.withRehearsal
import io.cratis.chronicle.IEventStore
import io.cratis.chronicle.branches.IBranches
import io.cratis.chronicle.eventSequences.AppendOptions
import io.cratis.chronicle.eventSequences.AppendResult
import io.cratis.chronicle.eventSequences.EventSequenceNumber
import io.cratis.chronicle.events.EventContext
import io.cratis.chronicle.events.EventType
import io.cratis.chronicle.events.EventTypeDescriptor
import io.cratis.chronicle.identity.Identity
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import io.cratis.chronicle.branches.RehearsalName as ChronicleRehearsalName

internal class ChronicleRehearsalsTests {
    private val staging = rehearsal("Staging") { chronicle { it.allowMerge() } }
    private val production = store("tenant-one")
    private val inStaging = store("tenant-one~staging")
    private val branches = mockk<IBranches>()
    private val rehearsals = ChronicleRehearsals(Rehearsals.of(staging)) { branches }

    init {
        coEvery { branches.registerRehearsal(any(), any()) } returns Unit
        every { branches.forRehearsal(ChronicleRehearsalName("Staging")) } returns inStaging
    }

    @Test
    fun `a command in a rehearsal appends to the rehearsal's event store, registered once with its merge setting`() = runBlocking {
        val event = Happened("one")
        val pipeline = pipeline(event)
        val stagingLog = inStaging.eventLog
        val productionLog = production.eventLog
        coEvery { stagingLog.append("key", event, any<AppendOptions>()) } returns AppendResult(EventSequenceNumber(0), emptyList(), emptyList(), true, null)

        repeat(2) {
            val result = withRehearsal(RehearsalContext(staging, trust = RehearsalTrust.Policy)) { pipeline.execute(KeyedCommand("key", event), options()) }
            assertTrue(result.isSuccess) { result.exceptionMessages.joinToString() }
        }

        coVerify(exactly = 2) { stagingLog.append("key", event, any<AppendOptions>()) }
        coVerify(exactly = 0) { productionLog.append(any<String>(), any<Any>(), any<AppendOptions>()) }
        coVerify(exactly = 1) { branches.registerRehearsal(ChronicleRehearsalName("Staging"), true) }
    }

    @Test
    fun `a command in production appends to production and registers nothing`() = runBlocking {
        val event = Happened("two")
        val eventLog = production.eventLog
        coEvery { eventLog.append("key", event, any<AppendOptions>()) } returns AppendResult(EventSequenceNumber(0), emptyList(), emptyList(), true, null)

        val result = pipeline(event).execute(KeyedCommand("key", event), options())
        assertTrue(result.isSuccess) { result.exceptionMessages.joinToString() }

        coVerify(exactly = 1) { eventLog.append("key", event, any<AppendOptions>()) }
        coVerify(exactly = 0) { branches.registerRehearsal(any(), any()) }
    }

    @Test
    fun `a failed registration is retried on the next use`() = runBlocking {
        coEvery { branches.registerRehearsal(any(), any()) } throws IllegalStateException("kernel down") andThen Unit
        assertSame(inStaging, rehearsals.eventStoreFor(production, RehearsalContext(staging)))
        assertSame(inStaging, rehearsals.eventStoreFor(production, RehearsalContext(staging)))
        assertSame(inStaging, rehearsals.eventStoreFor(production, RehearsalContext(staging)))
        coVerify(exactly = 2) { branches.registerRehearsal(ChronicleRehearsalName("Staging"), true) }
    }

    @Test
    fun `work handling an event runs in the event's rehearsal, declared or not`() {
        assertEquals(RehearsalContext.PRODUCTION, rehearsals.contextOf(eventContext("tenant-one")))
        val declared = rehearsals.contextOf(eventContext("tenant-one", ChronicleRehearsalName("staging")))
        assertSame(staging, declared.rehearsal)
        assertEquals(RehearsalTrust.Scope, declared.trust)
        assertEquals("Demo", rehearsals.contextOf(eventContext("tenant-one", ChronicleRehearsalName("Demo"))).name?.value())
        assertSame(staging, rehearsals.contextOf(eventContext("tenant-one~staging")).rehearsal)
        assertNull(rehearsals.contextOf(eventContext("tenant-one~main~fix")).rehearsal)
        assertEquals("tenant-one", ChronicleRehearsals.productionOf("tenant-one~staging~fix"))
    }

    @Test
    fun `reactor command side effects run in the rehearsal of the event`() = runBlocking {
        var ranIn: String? = "not run"
        val registry = ConcurrentCommandHandlerRegistry()
        registry.register(object : CommandHandler {
            override val commandType: Class<*> = KeyedCommand::class.java
            override val metadata: CommandDescriptor = CommandDescriptor("KeyedCommand", KeyedCommand::class.java.name)
            override suspend fun invoke(context: CommandContext): Any? {
                ranIn = currentRehearsal()?.value()
                assertEquals("Staging", context.rehearsal.name?.value())
                return null
            }
        })
        val handler = ChronicleCommandSideEffectHandler(
            DefaultCommandPipeline(registry),
            registry,
            EmptyServiceResolver,
            CoroutineScope(Dispatchers.Default),
            rehearsals
        )
        val result = handler.execute(KeyedCommand("key", Happened("x")), Any::class.java, eventContext("tenant-one~staging", ChronicleRehearsalName("Staging")))
        assertTrue(result.isSuccess) { result.exceptionMessages.joinToString() }
        assertEquals("Staging", ranIn)
    }

    @Test
    fun `audited actions are appended to the production event log of their tenant, keyed by the subject`() = runBlocking {
        val recorded = ArrayList<AuditRecord>()
        // Unconfined runs the append inside record(), so the test observes it without waiting.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val eventLog = production.eventLog
        val eventTypes = production.eventTypes
        coEvery { eventTypes.register(*anyVararg()) } returns Unit
        coEvery { eventLog.append(any<String>(), any<Any>()) } returns AppendResult(EventSequenceNumber(0), emptyList(), emptyList(), true, null)
        val audit = ChronicleAudit(Audit { recorded += it }, TenantEventStoreResolver { production }, scope)

        audit.record(AuditRecord(AuditAction.RehearsalSelectionRefused, "ada", "tenant-one", "Staging", "none", "not-available"))
        audit.record(AuditRecord(AuditAction.NonDefaultContextAccepted, null, "tenant-one", "Staging"))

        coVerify(exactly = 1) { eventLog.append(ChronicleAudit.ANONYMOUS_EVENT_SOURCE, any<Any>()) }
        coVerify(exactly = 1) {
            eventLog.append("ada", RehearsalSelectionRefused("tenant-one", "Staging", "none", "not-available"))
        }
        coVerify(exactly = 1) { eventTypes.register(*anyVararg()) }
        assertEquals(2, recorded.size)
    }

    private fun pipeline(event: Any): DefaultCommandPipeline {
        val registry = ConcurrentCommandHandlerRegistry()
        registry.register(object : CommandHandler {
            override val commandType: Class<*> = KeyedCommand::class.java
            override val metadata: CommandDescriptor = CommandDescriptor("KeyedCommand", KeyedCommand::class.java.name)
            override fun resolveCommandKey(command: Any): Any? = (command as KeyedCommand).key
            override suspend fun invoke(context: CommandContext): Any = event
        })
        val handler = ChronicleCommandResponseValueHandler(TenantEventStoreResolver { production }, registry, null, rehearsals)
        return DefaultCommandPipeline(registry, responseValueHandlers = listOf(handler))
    }

    private fun options() = CommandExecutionOptions(UUID.randomUUID(), ArcPrincipal.anonymous(), EmptyServiceResolver, "tenant-one", "tenant-one")

    private fun store(namespace: String): IEventStore {
        val eventLogFixture = emptyEventLog()
        return mockk {
            every { this@mockk.namespace } returns namespace
            every { name } returns "store"
            every { this@mockk.eventLog } returns eventLogFixture
            every { eventTypes } returns mockk()
        }
    }

    private fun eventContext(namespace: String, rehearsal: ChronicleRehearsalName? = null) = EventContext(
        sequenceNumber = 0,
        eventSourceId = "key",
        eventType = EventTypeDescriptor.unknown,
        occurred = Instant.EPOCH,
        correlationId = UUID.randomUUID(),
        causedBy = Identity("subject", "name", "user"),
        namespace = namespace,
        rehearsal = rehearsal
    )

    @Command
    private data class KeyedCommand(val key: String, val response: Any)

    @EventType
    private data class Happened(val value: String)

    private data object EmptyServiceResolver : ServiceResolver {
        override fun <T : Any> resolve(type: Class<T>): T? = null
    }
}
