// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.kotlin.springboot.conformance

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import org.springframework.stereotype.Component

/** Holds the live conformance revision and counts the subscriptions that observe it. */
@Component
public class ConformanceLiveSource(private val ledger: ConformanceLedger) {
    private val state = MutableStateFlow(listOf(ConformanceLiveView("live", 0)))

    /** Observes the revision; the ledger gauge is up while a collector is active. */
    public fun observe(): Flow<List<ConformanceLiveView>> = flow {
        ledger.liveOpened()
        try {
            emitAll(state)
        } finally {
            ledger.liveClosed()
        }
    }

    /** Sets the revision and pushes it to every subscriber. */
    public fun set(revision: Int): Unit = synchronized(this) {
        state.value = listOf(ConformanceLiveView("live", revision))
    }
}
