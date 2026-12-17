// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle

import io.cratis.arc.artifacts.Command
import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.commands.CommandContext
import io.cratis.arc.commands.CommandExecutionOptions
import io.cratis.arc.commands.CommandHandler
import io.cratis.arc.commands.ConcurrentCommandHandlerRegistry
import io.cratis.arc.commands.DefaultCommandPipeline
import io.cratis.arc.commands.ServiceResolver
import io.cratis.arc.metadata.CommandDescriptor
import io.cratis.arc.rehearsals.RehearsalContext
import io.cratis.arc.rehearsals.Rehearsals
import io.cratis.arc.rehearsals.currentRehearsal
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlay
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlays
import io.cratis.arc.rehearsals.rehearsal
import io.cratis.arc.rehearsals.withRehearsal
import io.cratis.arc.tenancy.TenantId
import io.cratis.arc.tenancy.withTenant
import io.cratis.chronicle.IEventStore
import io.cratis.chronicle.branches.BranchId
import io.cratis.chronicle.branches.BranchLease
import io.cratis.chronicle.branches.BranchName
import io.cratis.chronicle.branches.IBranch
import io.cratis.chronicle.branches.IBranches
import io.cratis.chronicle.eventSequences.AppendOptions
import io.cratis.chronicle.eventSequences.AppendResult
import io.cratis.chronicle.eventSequences.EventSequenceNumber
import io.cratis.chronicle.events.EventType
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.time.Duration
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import io.cratis.chronicle.branches.RehearsalName as ChronicleRehearsalName

internal class RehearsalBranchesTests {
    private val staging = rehearsal("Staging")
    private val production = store("tenant-one")
    private val branches = mockk<IBranches>()
    private val rehearsals = ChronicleRehearsals(Rehearsals.of(staging)) { branches }
    private val resolver = TenantEventStoreResolver { namespace -> production.takeIf { namespace == null || namespace == "tenant-one" } }
    private val rehearsalBranches = RehearsalBranches(resolver, rehearsals)
    private val lease = BranchLease(Duration.ofHours(4), Duration.ofDays(1))
    private val name = BranchName("Simulation")
    private val id = BranchId("simulation-1")

    init {
        coEvery { branches.registerRehearsal(any(), any()) } returns Unit
    }

    @Test
    fun `a branch started in production is a branch of production`() = runBlocking {
        val started = branch("tenant-one~main~hrjj3msa7y", "Main", 12)
        coEvery { branches.start(name, id, lease, listOf("pricing")) } returns started

        assertSame(started, withTenant(TenantId("tenant-one")) { rehearsalBranches.start(name, id, lease, listOf("pricing")) })
        coVerify(exactly = 0) { branches.registerRehearsal(any(), any()) }
    }

    @Test
    fun `a branch started in a rehearsal is a branch of the rehearsal, registered first`() = runBlocking {
        val started = branch("tenant-one~staging~hrjj3msa7y", "Staging", 3)
        coEvery { branches.start(name, id, ChronicleRehearsalName("Staging"), lease, emptyList()) } returns started

        val result = withRehearsal(RehearsalContext(staging)) { rehearsalBranches.start(name, id, lease, emptyList()) }

        assertSame(started, result)
        coVerify(exactly = 1) { branches.registerRehearsal(ChronicleRehearsalName("Staging"), false) }
    }

    @Test
    fun `work in a branch cannot start another branch`() {
        val running = branch("tenant-one~main~zklycewkdo", "Main", 1)

        val refused = assertThrows(BranchCannotStartInABranch::class.java) {
            runBlocking { rehearsalBranches.runIn(running) { rehearsalBranches.start(name, id, lease, emptyList()) } }
        }

        assertTrue(refused.message!!.contains("tenant-one~main~zklycewkdo"))
        assertThrows(BranchCannotStartInABranch::class.java) {
            rehearsalBranches.callIn(running) { runBlocking { rehearsalBranches.start(name, id, ChronicleRehearsalName("Staging"), lease, emptyList()) } }
        }
        coVerify(exactly = 0) { branches.start(any(), any(), any<BranchLease>(), any()) }
    }

    @Test
    fun `getting a branch reads the catalog of the tenant's production namespace`() = runBlocking {
        val existing = branch("tenant-one~main~hrjj3msa7y", "Main", 12)
        coEvery { branches.get(name, id) } returns existing
        coEvery { branches.getOpen(name) } returns listOf(existing)

        assertSame(existing, rehearsalBranches.get(name, id))
        assertEquals(listOf(existing), rehearsalBranches.getOpen(name))
    }

    @Test
    fun `a tenant without an event store has no branches`() {
        assertThrows(IllegalStateException::class.java) {
            runBlocking { withTenant(TenantId("tenant-two")) { rehearsalBranches.get(name, id) } }
        }
    }

    @Test
    fun `work in a branch reads through the branch's overlay and runs in its origin's rehearsal`() = runBlocking {
        val ofProduction = branch("tenant-one~main~hrjj3msa7y", "Main", 12)
        val ofStaging = branch("tenant-one~staging~hrjj3msa7y", "Staging", 3)

        rehearsalBranches.runIn(ofProduction) {
            assertEquals(ReadModelOverlay.forBranch("simulation-1", null, 12), ReadModelOverlays.current())
            assertNull(currentRehearsal())
            assertSame(ofProduction, currentBranch())
        }
        rehearsalBranches.runIn(ofStaging) {
            assertEquals(listOf("staging~hrjj3msa7y", "staging"), ReadModelOverlays.current().suffixes)
            assertEquals("Staging", currentRehearsal()?.value())
        }
        assertNull(currentBranch())
        assertFalse(rehearsalBranches.callIn(ofProduction) { ReadModelOverlays.current().isProduction })
        assertTrue(ReadModelOverlays.current().isProduction)
    }

    @Test
    fun `a command in a branch appends to the branch's event store`() = runBlocking {
        val event = Happened("one")
        val inBranch = store("tenant-one~main~hrjj3msa7y")
        val branch = branch("tenant-one~main~hrjj3msa7y", "Main", 12, inBranch)
        val branchLog = inBranch.eventLog
        val productionLog = production.eventLog
        coEvery { branchLog.append("key", event, any<AppendOptions>()) } returns
            AppendResult(EventSequenceNumber(13), emptyList(), emptyList(), true, null)

        val result = rehearsalBranches.runIn(branch) { pipeline(event).execute(KeyedCommand("key"), options("tenant-one")) }

        assertTrue(result.isSuccess) { result.exceptionMessages.joinToString() }
        coVerify(exactly = 1) { branchLog.append("key", event, any<AppendOptions>()) }
        coVerify(exactly = 0) { productionLog.append(any<String>(), any<Any>(), any<AppendOptions>()) }
    }

    @Test
    fun `a command for another tenant never appends to a branch of this one`() = runBlocking {
        val event = Happened("two")
        val inBranch = store("other~main~hrjj3msa7y")
        val branch = branch("other~main~hrjj3msa7y", "Main", 12, inBranch)

        val result = rehearsalBranches.runIn(branch) { pipeline(event).execute(KeyedCommand("key"), options("tenant-one")) }

        assertFalse(result.isSuccess)
        coVerify(exactly = 0) { inBranch.eventLog.append(any<String>(), any<Any>(), any<AppendOptions>()) }
    }

    private fun pipeline(event: Any): DefaultCommandPipeline {
        val registry = ConcurrentCommandHandlerRegistry()
        registry.register(object : CommandHandler {
            override val commandType: Class<*> = KeyedCommand::class.java
            override val metadata: CommandDescriptor = CommandDescriptor("KeyedCommand", KeyedCommand::class.java.name)
            override fun resolveCommandKey(command: Any): Any? = (command as KeyedCommand).key
            override suspend fun invoke(context: CommandContext): Any = event
        })
        val handler = ChronicleCommandResponseValueHandler(resolver, registry, null, rehearsals)
        return DefaultCommandPipeline(registry, responseValueHandlers = listOf(handler))
    }

    private fun options(tenant: String) =
        CommandExecutionOptions(UUID.randomUUID(), ArcPrincipal.anonymous(), EmptyServiceResolver, tenant, tenant)

    private fun branch(namespace: String, origin: String, forkPoint: Long, eventStore: IEventStore? = null): IBranch = mockk {
        every { this@mockk.name } returns this@RehearsalBranchesTests.name
        every { this@mockk.id } returns this@RehearsalBranchesTests.id
        every { this@mockk.namespace } returns namespace
        every { this@mockk.origin } returns origin
        every { this@mockk.forkPoint } returns EventSequenceNumber(forkPoint)
        eventStore?.let { every { getEventStore() } returns it }
    }

    private fun store(namespace: String): IEventStore {
        val eventLogFixture = emptyEventLog()
        return mockk {
            every { this@mockk.namespace } returns namespace
            every { name } returns "store"
            every { this@mockk.eventLog } returns eventLogFixture
        }
    }

    @Command
    private data class KeyedCommand(val key: String)

    @EventType
    private data class Happened(val value: String)

    private data object EmptyServiceResolver : ServiceResolver {
        override fun <T : Any> resolve(type: Class<T>): T? = null
    }
}
