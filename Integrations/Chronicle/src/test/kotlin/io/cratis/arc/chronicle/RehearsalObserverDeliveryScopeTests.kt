// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle

import io.cratis.arc.rehearsals.RehearsalCoroutineContext
import io.cratis.arc.rehearsals.RehearsalTrust
import io.cratis.arc.rehearsals.Rehearsals
import io.cratis.arc.rehearsals.currentRehearsal
import io.cratis.arc.rehearsals.rehearsal
import io.cratis.arc.rehearsals.rehearsalContextOnCurrentThread
import io.cratis.chronicle.observation.ObserverDeliveryContext
import io.cratis.chronicle.observation.ObserverDeliveryKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

internal class RehearsalObserverDeliveryScopeTests {
    private val scope = RehearsalObserverDeliveryScope(ChronicleRehearsals(Rehearsals.of(rehearsal("Staging"))))

    private fun delivered(namespace: String): Pair<String?, String?> = runBlocking {
        val context = ObserverDeliveryContext("store", namespace, "Notify", ObserverDeliveryKind.REACTOR, Any::class.java)
        withContext(Dispatchers.Default + scope.enter(context)) {
            currentRehearsal()?.value() to rehearsalContextOnCurrentThread().name?.value()
        }
    }

    @Test
    fun `a delivery from a rehearsal namespace runs in that rehearsal, also for blocking code, declared or not`() {
        assertEquals("Staging" to "Staging", delivered("tenant-one~staging"))
        assertEquals("demo" to "demo", delivered("tenant-one~demo"))
        val context = ObserverDeliveryContext("store", "tenant-one~staging", "Notify", ObserverDeliveryKind.REDUCER, Any::class.java)
        val entered = scope.enter(context)[RehearsalCoroutineContext]!!.rehearsal
        assertEquals(RehearsalTrust.Scope, entered.trust)
    }

    @Test
    fun `a delivery from production or a branch of production runs in production`() {
        assertEquals(null to null, delivered("tenant-one"))
        val (current, onThread) = delivered("tenant-one~main~fix")
        assertNull(current)
        assertNull(onThread)
    }
}
