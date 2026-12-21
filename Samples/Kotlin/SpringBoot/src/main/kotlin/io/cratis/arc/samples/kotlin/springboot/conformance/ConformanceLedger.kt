// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.kotlin.springboot.conformance

import io.cratis.arc.queries.ObservableQueryEmissionVerdict
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/** Counts handler executions so the paired HTTP conformance fixture can prove a rejected request never ran. */
@Component
public class ConformanceLedger {
    private val register = AtomicInteger()
    private val authenticated = AtomicInteger()
    private val admin = AtomicInteger()
    private val echo = AtomicInteger()
    private val note = AtomicInteger()
    private val defaulted = AtomicInteger()
    private val slot = AtomicInteger()
    private val ranked = AtomicInteger()
    private val live = AtomicInteger()
    private val secured = AtomicInteger()
    private val revisionsEvaluated = ConcurrentLinkedQueue<ConformanceRevisionEvaluated>()

    /** Records one executed [RegisterConformanceItem]. */
    public fun register() {
        register.incrementAndGet()
    }

    /** Records one executed [AuthenticatedConformanceCommand]. */
    public fun authenticated() {
        authenticated.incrementAndGet()
    }

    /** Records one executed [AdminConformanceCommand]. */
    public fun admin() {
        admin.incrementAndGet()
    }

    /** Records one executed [ConformanceEcho] query. */
    public fun echo() {
        echo.incrementAndGet()
    }

    /** Records one executed [RecordConformanceNote]. */
    public fun note() {
        note.incrementAndGet()
    }

    /** Records one executed [ApplyConformanceDefault]. */
    public fun defaulted() {
        defaulted.incrementAndGet()
    }

    /** Records one executed [ScheduleConformanceSlot]. */
    public fun slot() {
        slot.incrementAndGet()
    }

    /** Records one executed [ConformanceRankedView] query. */
    public fun ranked() {
        ranked.incrementAndGet()
    }

    /** Records one subscription to the live source starting. */
    public fun liveOpened() {
        live.incrementAndGet()
    }

    /** Records one subscription to the live source ending. */
    public fun liveClosed() {
        live.decrementAndGet()
    }

    /** Records one executed [ConformanceSecuredView] query. */
    public fun secured() {
        secured.incrementAndGet()
    }

    /** Records the verdict for a guarded revision. */
    public fun revisionEvaluated(revision: Int, verdict: ObservableQueryEmissionVerdict) {
        val outcome = when (verdict) {
            ObservableQueryEmissionVerdict.ALLOW -> "allow"
            ObservableQueryEmissionVerdict.SUPPRESS -> "suppress"
            ObservableQueryEmissionVerdict.DENY_AND_TERMINATE -> "deny"
        }
        revisionsEvaluated.add(ConformanceRevisionEvaluated(revision, outcome))
    }

    /** Reads the current counters and guard verdicts. */
    public fun snapshot(): ConformanceLedgerView = ConformanceLedgerView(
        register.get(), authenticated.get(), admin.get(), echo.get(), note.get(), defaulted.get(), slot.get(), ranked.get(),
        live.get(), secured.get(), revisionsEvaluated.toList()
    )
}
