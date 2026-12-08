// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.commands.CommandContext
import io.cratis.arc.commands.CommandHandler
import io.cratis.arc.commands.ServiceResolver
import io.cratis.arc.metadata.CommandDescriptor
import io.cratis.arc.queries.FullyQualifiedQueryName
import io.cratis.arc.queries.QueryContext
import io.cratis.arc.queries.QueryRequest
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AvailablePartsQueryTest {
    private val memory = InMemoryAvailability()

    private data object Dock

    private class Handler : CommandHandler {
        override val commandType: Class<*> = Dock::class.java
        override val metadata = CommandDescriptor("Dock", commandType.name, location = listOf("io", "cratis", "Fleet", "Vessels", "Docking"))
        override val allowsAnonymous: Boolean = false
        override suspend fun invoke(context: CommandContext): Any? = null
    }

    private class NoServices : ServiceResolver {
        override fun <T : Any> resolve(type: Class<T>): T? = null
    }

    private fun query(): AvailablePartsQuery = AvailablePartsQuery(
        AvailabilityService(
            AvailabilityOptions(
                AvailabilityDefinition(parts = mapOf(Dock::class.java.name to listOf(AvailabilityExpression.availableFor("Plus")))),
                memory,
                memory
            ),
            listOf(Handler()),
            emptyList(),
            segmentsToSkip = 2
        )
    )

    private fun context(query: AvailablePartsQuery, arguments: Map<String, Any?> = emptyMap()) = QueryContext(
        UUID.randomUUID(),
        QueryRequest(query.fullyQualifiedName, arguments),
        query.fullyQualifiedName,
        ArcPrincipal("Ada", true),
        "acme",
        null,
        NoServices(),
        null,
        false
    )

    @Suppress("UNCHECKED_CAST")
    private suspend fun flow(query: AvailablePartsQuery, arguments: Map<String, Any?> = emptyMap()): Flow<AvailableParts> =
        query.perform(context(query, arguments)) as Flow<AvailableParts>

    @Test
    fun `it emits what is not available first and again when an audience is granted`(): Unit = runBlocking {
        val query = query()
        val emitted = withTimeout(10_000) {
            coroutineScope {
                val collected = async { flow(query).take(2).toList() }
                delay(300)
                memory.grantToSystem("Plus")
                collected.await()
            }
        }
        assertEquals(listOf(Dock::class.java.name), emitted[0].unavailable.map { it.name })
        assertEquals("Fleet", emitted[0].unavailable[0].module)
        assertEquals("Vessels", emitted[0].unavailable[0].feature)
        assertEquals("Docking", emitted[0].unavailable[0].slice)
        assertEquals(emptyList<UnavailablePart>(), emitted[1].unavailable)
    }

    @Test
    fun `it answers for one part when asked about it`(): Unit = runBlocking {
        val query = query()
        val first = withTimeout(10_000) { flow(query, mapOf("part" to "Other")).take(1).toList() }
        assertEquals(emptyList<UnavailablePart>(), first[0].unavailable)
    }
}
