// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.javaspringboot.conformance;

import io.cratis.arc.artifacts.FromServices;
import io.cratis.arc.artifacts.ReadModel;
import io.cratis.arc.authorization.AllowAnonymous;
import io.cratis.arc.queries.Path;
import java.util.List;

/** The conformance ledger probe; reading it does not count. */
@ReadModel
@AllowAnonymous
public record ConformanceLedgerView(
    int register, int authenticated, int admin, int echo, int note, int defaulted, int slot, int ranked, int live, int secured,
    List<ConformanceRevisionEvaluated> revisionsEvaluated) {
    /**
     * Gets the current counters and guard verdicts.
     *
     * @param ledger The ledger.
     * @return The counters and guard verdicts.
     */
    @Path("/api/conformance/ledger")
    public static ConformanceLedgerView current(@FromServices ConformanceLedger ledger) {
        return ledger.snapshot();
    }
}
