// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.javaspringboot.conformance;

import io.cratis.arc.queries.ObservableQueryEmissionVerdict;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/** Counts handler executions so the paired HTTP conformance fixture can prove a rejected request never ran. */
@Component
public final class ConformanceLedger {
    private final AtomicInteger register = new AtomicInteger();
    private final AtomicInteger authenticated = new AtomicInteger();
    private final AtomicInteger admin = new AtomicInteger();
    private final AtomicInteger echo = new AtomicInteger();
    private final AtomicInteger note = new AtomicInteger();
    private final AtomicInteger defaulted = new AtomicInteger();
    private final AtomicInteger slot = new AtomicInteger();
    private final AtomicInteger ranked = new AtomicInteger();
    private final AtomicInteger live = new AtomicInteger();
    private final AtomicInteger secured = new AtomicInteger();
    private final ConcurrentLinkedQueue<ConformanceRevisionEvaluated> revisionsEvaluated = new ConcurrentLinkedQueue<>();

    /** Records one executed {@link RegisterConformanceItem}. */
    public void register() {
        register.incrementAndGet();
    }

    /** Records one executed {@link AuthenticatedConformanceCommand}. */
    public void authenticated() {
        authenticated.incrementAndGet();
    }

    /** Records one executed {@link AdminConformanceCommand}. */
    public void admin() {
        admin.incrementAndGet();
    }

    /** Records one executed {@link ConformanceEcho} query. */
    public void echo() {
        echo.incrementAndGet();
    }

    /** Records one executed {@link RecordConformanceNote}. */
    public void note() {
        note.incrementAndGet();
    }

    /** Records one executed {@link ApplyConformanceDefault}. */
    public void defaulted() {
        defaulted.incrementAndGet();
    }

    /** Records one executed {@link ScheduleConformanceSlot}. */
    public void slot() {
        slot.incrementAndGet();
    }

    /** Records one executed {@link ConformanceRankedView} query. */
    public void ranked() {
        ranked.incrementAndGet();
    }

    /** Records one subscription to the live source starting. */
    public void liveOpened() {
        live.incrementAndGet();
    }

    /** Records one subscription to the live source ending. */
    public void liveClosed() {
        live.decrementAndGet();
    }

    /** Records one executed {@link ConformanceSecuredView} query. */
    public void secured() {
        secured.incrementAndGet();
    }

    /**
     * Records the verdict for a guarded revision.
     *
     * @param revision The evaluated revision.
     * @param verdict The guard verdict.
     */
    public void revisionEvaluated(int revision, ObservableQueryEmissionVerdict verdict) {
        var outcome = switch (verdict) {
            case ALLOW -> "allow";
            case SUPPRESS -> "suppress";
            case DENY_AND_TERMINATE -> "deny";
        };
        revisionsEvaluated.add(new ConformanceRevisionEvaluated(revision, outcome));
    }

    /**
     * Reads the current counters and guard verdicts.
     *
     * @return The counters and guard verdicts.
     */
    public ConformanceLedgerView snapshot() {
        return new ConformanceLedgerView(
            register.get(), authenticated.get(), admin.get(), echo.get(), note.get(), defaulted.get(), slot.get(), ranked.get(),
            live.get(), secured.get(), List.copyOf(revisionsEvaluated));
    }
}
