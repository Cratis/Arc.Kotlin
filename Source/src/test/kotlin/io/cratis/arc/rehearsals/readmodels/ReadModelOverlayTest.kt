// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals.readmodels

import io.cratis.arc.rehearsals.RehearsalContext
import io.cratis.arc.rehearsals.RehearsalDefinition
import io.cratis.arc.rehearsals.RehearsalName
import io.cratis.arc.rehearsals.rehearsalContextOnCurrentThread
import io.cratis.arc.rehearsals.withRehearsal
import io.cratis.fundamentals.concepts.ConceptAs
import java.util.UUID
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReadModelOverlayTest {
    private val staging = RehearsalName("Staging")

    @Test
    fun `branch suffixes follow the vectors Chronicle pins`() {
        assertEquals("zklycewkdo", ReadModelOverlay.branchSuffixFor("a"))
        assertEquals("hrjj3msa7y", ReadModelOverlay.branchSuffixFor("simulation-1"))
    }

    @Test
    fun `a rehearsal reads its own read models over production`() {
        val overlay = ReadModelOverlay.forRehearsal(staging)

        assertFalse(overlay.isProduction)
        assertEquals(listOf("staging"), overlay.suffixes)
        assertEquals("accounts~staging", overlay.apply("accounts", 0))
        assertNull(overlay.forkPoint)
        assertEquals("acme~staging", overlay.layers[0].eventStoreNamespace("acme"))
        assertEquals("branch-tombstones", overlay.layers[0].eventStoreName("branch-tombstones"))
    }

    @Test
    fun `a branch of production reads production at its fork point and keeps its data in production's event store`() {
        val overlay = ReadModelOverlay.forBranch("a", null, 42)

        assertEquals(listOf("zklycewkdo"), overlay.suffixes)
        assertEquals(42L, overlay.forkPoint)
        assertEquals("acme", overlay.layers[0].eventStoreNamespace("acme"))
        assertEquals("branch-tombstones~zklycewkdo", overlay.layers[0].eventStoreName("branch-tombstones"))
    }

    @Test
    fun `a branch of a rehearsal reads the rehearsal live`() {
        val overlay = ReadModelOverlay.forBranch("a", staging, 42)

        assertEquals(listOf("staging~zklycewkdo", "staging"), overlay.suffixes)
        assertNull(overlay.forkPoint)
        assertEquals("acme~staging", overlay.layers[0].eventStoreNamespace("acme"))
        assertEquals("branch-tombstones~zklycewkdo", overlay.layers[0].eventStoreName("branch-tombstones"))
        assertEquals(ReadModelOverlay.forBranch("a", RehearsalName("staging")), overlay)
    }

    @Test
    fun `production is not a layer`() {
        assertThrows(ReadModelOverlayLayerIsEmpty::class.java) { ReadModelOverlayLayer(null, "") }
        assertTrue(ReadModelOverlay.PRODUCTION.isProduction)
    }

    @Test
    fun `canonical keys parse into key members and concepts`() {
        val id = UUID.randomUUID()

        assertEquals(id, ReadModelOverlayKeys.parse(id.toString(), UUID::class.java))
        assertEquals(42L, ReadModelOverlayKeys.parse("42", Long::class.javaPrimitiveType!!))
        assertEquals("abc", ReadModelOverlayKeys.parse("abc", String::class.java))
        assertNull(ReadModelOverlayKeys.parse("not-a-number", Int::class.javaObjectType))
        assertEquals(AccountId(id), ReadModelOverlayKeys.parse(id.toString(), AccountId::class.java))
        assertTrue(ReadModelOverlayKeys.isCompositeKey("~k1:a|b"))
        assertFalse(ReadModelOverlayKeys.isCompositeKey("a"))
    }

    @Test
    fun `the current overlay is the entered one, then the rehearsal of the work, then production`() = runBlocking {
        assertEquals(ReadModelOverlay.PRODUCTION, ReadModelOverlays.current())
        val branch = ReadModelOverlay.forBranch("a", null, 1)

        withRehearsal(RehearsalContext(RehearsalDefinition(staging))) {
            assertEquals(ReadModelOverlay.forRehearsal(staging), ReadModelOverlays.current())
            withReadModelOverlay(branch) {
                assertEquals(branch, ReadModelOverlays.current())
            }
            ReadModelOverlays.enter(branch).use {
                assertEquals(branch, ReadModelOverlays.current())
            }
            assertEquals(ReadModelOverlay.forRehearsal(staging), ReadModelOverlays.current())
        }
        assertEquals(ReadModelOverlay.PRODUCTION, ReadModelOverlays.current())
    }

    @Test
    fun `the rehearsal and the overlay follow the work across threads and leave the thread afterwards`() = runBlocking {
        val executor = Executors.newFixedThreadPool(2)
        val dispatcher = executor.asCoroutineDispatcher()
        val branch = ReadModelOverlay.forBranch("b", staging)
        try {
            withContext(dispatcher) {
                withRehearsal(RehearsalContext(RehearsalDefinition(staging))) {
                    withReadModelOverlay(branch) {
                        repeat(20) {
                            yield()
                            assertEquals(branch, ReadModelOverlays.current())
                            assertEquals(staging, rehearsalContextOnCurrentThread().name)
                        }
                    }
                }
            }
            val leftBehind = List(4) { executor.submit<Pair<ReadModelOverlay, RehearsalContext>> { ReadModelOverlays.current() to rehearsalContextOnCurrentThread() } }
            leftBehind.forEach { future ->
                assertEquals(ReadModelOverlay.PRODUCTION to RehearsalContext.PRODUCTION, future.get())
            }
        } finally {
            dispatcher.close()
        }
    }

    class AccountId(private val value: UUID) : ConceptAs<UUID> {
        override fun value(): UUID = value

        override fun equals(other: Any?): Boolean = other is AccountId && other.value == value

        override fun hashCode(): Int = value.hashCode()
    }
}
