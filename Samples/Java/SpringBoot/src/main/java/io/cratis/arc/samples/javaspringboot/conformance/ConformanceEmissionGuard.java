// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.javaspringboot.conformance;

import io.cratis.arc.queries.GuardObservableQueryEmission;
import io.cratis.arc.queries.ObservableQueryEmissionContext;
import io.cratis.arc.queries.ObservableQueryEmissionVerdict;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.springframework.stereotype.Component;

/** Suppresses or denies the marked guarded conformance revisions and allows every other emission. */
@Component
public final class ConformanceEmissionGuard implements GuardObservableQueryEmission {
    private static final int SUPPRESS_REVISION = 1;
    private static final int DENY_REVISION = 3;
    private final ConformanceLedger ledger;

    /**
     * Initializes a guard that records its verdicts in the ledger.
     *
     * @param ledger The conformance ledger.
     */
    public ConformanceEmissionGuard(ConformanceLedger ledger) {
        this.ledger = ledger;
    }

    /** Checks the revision on the rendered guarded row, if present. */
    @Override
    public CompletionStage<ObservableQueryEmissionVerdict> guard(ObservableQueryEmissionContext context) {
        var verdict = ObservableQueryEmissionVerdict.ALLOW;
        if (context.getData() instanceof List<?> rows && !rows.isEmpty() && rows.get(0) instanceof ConformanceGuardedView row) {
            verdict = switch (row.revision()) {
                case SUPPRESS_REVISION -> ObservableQueryEmissionVerdict.SUPPRESS;
                case DENY_REVISION -> ObservableQueryEmissionVerdict.DENY_AND_TERMINATE;
                default -> ObservableQueryEmissionVerdict.ALLOW;
            };
            ledger.revisionEvaluated(row.revision(), verdict);
        }
        return CompletableFuture.completedFuture(verdict);
    }
}
