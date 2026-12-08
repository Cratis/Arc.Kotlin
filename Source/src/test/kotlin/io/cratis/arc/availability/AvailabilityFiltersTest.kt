// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.commands.CommandContext
import io.cratis.arc.commands.CommandHandler
import io.cratis.arc.commands.ConcurrentCommandHandlerRegistry
import io.cratis.arc.commands.ServiceResolver
import io.cratis.arc.http.ArcHttpStatus
import io.cratis.arc.http.ArcHttpStatusMapper
import io.cratis.arc.metadata.CommandDescriptor
import io.cratis.arc.metadata.QueryDescriptor
import io.cratis.arc.queries.ConcurrentQueryPerformerRegistry
import io.cratis.arc.queries.FullyQualifiedQueryName
import io.cratis.arc.queries.QueryContext
import io.cratis.arc.queries.QueryPerformer
import io.cratis.arc.queries.QueryRequest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AvailabilityFiltersTest {
    private val memory = InMemoryAvailability()
    private val caller = ArcPrincipal("Ada", true)

    private data class DockVessel(val vesselId: String = "v1")
    private data object PayInvoice

    @AvailableFor("Plus", "Admin")
    @AvailableNot("Trial")
    private data class Annotated(val id: String = "a")

    private class Handler(type: Class<*>, name: String) : CommandHandler {
        override val commandType: Class<*> = type
        override val metadata = CommandDescriptor(name, type.name, location = type.name.substringBeforeLast('.').split('.'))
        override val allowsAnonymous: Boolean = false
        override suspend fun invoke(context: CommandContext): Any? = null
    }

    private class Performer(owner: String, name: String) : QueryPerformer {
        override val descriptor = QueryDescriptor(name, owner, "kotlin.String", location = owner.split('.'))
        override val fullyQualifiedName = FullyQualifiedQueryName("$owner.$name")
        override val allowsAnonymous: Boolean = false
        override val supportsPaging: Boolean = false
        override suspend fun perform(context: QueryContext): Any? = null
    }

    private class NoServices : ServiceResolver {
        override fun <T : Any> resolve(type: Class<T>): T? = null
    }

    private fun service(audiences: AudienceSource = memory): AvailabilityService {
        val handlers = listOf(Handler(DockVessel::class.java, "DockVessel"), Handler(PayInvoice::class.java, "PayInvoice"))
        val dock = DockVessel::class.java.name
        val pay = PayInvoice::class.java.name
        val definition = AvailabilityDefinition(
            blocks = mapOf("Paid" to AvailabilityExpression.availableFor("Plus", "Admin")),
            parts = mapOf(
                dock to listOf(AvailabilityExpression.availableFor("Plus")),
                pay to listOf(AvailabilityExpression.availableWith("Paid"))
            )
        )
        return AvailabilityService(
            AvailabilityOptions(definition, audiences, memory),
            handlers,
            listOf(Performer("io.cratis.Fleet.Open", "ping")),
            segmentsToSkip = 2
        )
    }

    private fun commandContext(command: Any = DockVessel()) = CommandContext(
        UUID.randomUUID(), command, command.javaClass, caller, "acme", serviceResolver = NoServices()
    )

    private fun queryContext(): QueryContext {
        val name = FullyQualifiedQueryName("io.cratis.Fleet.Open.ping")
        return QueryContext(UUID.randomUUID(), QueryRequest(name), name, caller, "acme", null, NoServices(), null, false)
    }

    @Test
    fun `a command whose audience is not held is refused as not available`() = runBlocking {
        val result = CommandAvailabilityFilter(service()).execute(commandContext())
        assertFalse(result.isAuthorized)
        assertEquals("NotAvailable", result.authorizationFailureReason)
        assertEquals(ArcHttpStatus.FORBIDDEN, ArcHttpStatusMapper.map(result))
    }

    @Test
    fun `a command is available once the audience is granted`() = runBlocking {
        memory.grantToTenant("acme", "Plus")
        assertTrue(CommandAvailabilityFilter(service()).execute(commandContext()).isAuthorized)
    }

    @Test
    fun `a suspended level is refused as suspended whatever the gates say`() = runBlocking {
        memory.grantToSystem("Plus")
        val filter = CommandAvailabilityFilter(service())
        assertTrue(filter.execute(commandContext()).isAuthorized)
        // With two segments skipped the commands sit in the feature "arc", slice "availability".
        memory.suspend("arc/availability")
        val result = filter.execute(commandContext())
        assertFalse(result.isAuthorized)
        assertEquals("Suspended", result.authorizationFailureReason)
        memory.resume("arc/availability")
        assertTrue(filter.execute(commandContext()).isAuthorized)
    }

    @Test
    fun `a block is decided through its named gate`() = runBlocking {
        val filter = CommandAvailabilityFilter(service())
        assertFalse(filter.execute(commandContext(PayInvoice)).isAuthorized)
        memory.grantToSystem("Admin")
        assertTrue(filter.execute(commandContext(PayInvoice)).isAuthorized)
    }

    @Test
    fun `audiences that cannot be read are retryable and never a denial`() = runBlocking {
        val failing = AudienceSource { throw IllegalStateException("the audience store is down") }
        val result = CommandAvailabilityFilter(service(failing)).execute(commandContext())
        assertTrue(result.isAuthorized)
        assertTrue(result.isRetryable)
        assertFalse(result.isSuccess)
        assertEquals(ArcHttpStatus.SERVICE_UNAVAILABLE, ArcHttpStatusMapper.map(result))
    }

    @Test
    fun `a query with no gate is left alone`() = runBlocking {
        assertTrue(QueryAvailabilityFilter(service()).execute(queryContext()).isAuthorized)
    }

    @Test
    fun `a query declared by a gated owner is refused with the reason`() = runBlocking {
        val gated = AvailabilityService(
            AvailabilityOptions(
                AvailabilityDefinition(parts = mapOf("io.cratis.Fleet.Open" to listOf(AvailabilityExpression.availableFor("Plus")))),
                memory, memory
            ),
            emptyList(),
            listOf(Performer("io.cratis.Fleet.Open", "ping"))
        )
        val result = QueryAvailabilityFilter(gated).execute(queryContext())
        assertFalse(result.isAuthorized)
        assertEquals("NotAvailable", result.authorizationFailureReason)
        assertEquals(ArcHttpStatus.FORBIDDEN, ArcHttpStatusMapper.map(result))
    }

    @Test
    fun `what is not available lists where each part belongs and why`() = runBlocking {
        val unavailable = service().unavailable(AvailabilityCaller("acme", caller))
        assertEquals(2, unavailable.size)
        assertTrue(unavailable.all { it.reason == "NotAvailable" })
        assertEquals(listOf(DockVessel::class.java.name, PayInvoice::class.java.name).sorted(), unavailable.map { it.name })
        memory.grantToSystem("Plus")
        assertEquals(emptyList<UnavailablePart>(), service().unavailable(AvailabilityCaller("acme", caller)))
    }

    @Test
    fun `a change of audience tells the listeners and stops when closed`() {
        var changes = 0
        val handle = service().onChanged { changes++ }
        memory.grantToUser("Ada", "Plus")
        assertEquals(1, changes)
        handle.close()
        memory.grantToUser("Ada", "Admin")
        assertEquals(1, changes)
    }

    @Test
    fun `the tree names every part by the full name the server reports`() {
        val tree = service().tree()
        assertTrue(tree.contains("export const availability = {"))
        assertTrue(tree.contains("DockVessel: '${DockVessel::class.java.name}'"))
        assertTrue(tree.contains("ping: 'io.cratis.Fleet.Open.ping'"))
        assertTrue(tree.trimEnd().endsWith("} as const;"))
    }

    @Test
    fun `a level named like a member of a node is refused`() {
        val part = AvailabilityPart("A.Dock", AvailabilityPartKind.Command, "A", "reason", "X")
        val error = assertThrows(AvailabilityTreeException::class.java) { renderAvailabilityTree(listOf(part)) }
        assertTrue(error.message!!.contains("'A.reason'"))
    }

    @Test
    fun `a part and a level cannot share a name`() {
        val parts = listOf(
            AvailabilityPart("A.Dock", AvailabilityPartKind.Command, "A", "", ""),
            AvailabilityPart("A.X.Open", AvailabilityPartKind.Command, "A", "Dock", "")
        )
        assertThrows(AvailabilityTreeException::class.java) { renderAvailabilityTree(parts) }
        assertEquals("{}", renderAvailabilityTree(emptyList()).substringAfter("availability = ").substringBefore(" as const"))
    }

    @Test
    fun `gates declared with annotations on the command class are decided, stacked ones all holding`() = runBlocking {
        val handler = Handler(Annotated::class.java, "Annotated")
        val annotated = AvailabilityService(AvailabilityOptions(AvailabilityDefinition(), memory, memory), listOf(handler), emptyList(), 2)
        val filter = CommandAvailabilityFilter(annotated)
        assertFalse(filter.execute(commandContext(Annotated())).isAuthorized)
        memory.grantToSystem("Admin")
        assertTrue(filter.execute(commandContext(Annotated())).isAuthorized)
        memory.grantToSystem("Trial")
        assertFalse(filter.execute(commandContext(Annotated())).isAuthorized)
        assertEquals(
            listOf(
                AvailabilityExpression.For("Plus").let { AvailabilityExpression.Any(listOf(it, AvailabilityExpression.For("Admin"))) },
                AvailabilityExpression.Not("Trial")
            ),
            availabilityGatesOf(Annotated::class.java)
        )
    }
}
