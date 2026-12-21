// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.kotlin.springboot.conformance

import io.cratis.arc.artifacts.FromServices
import io.cratis.arc.artifacts.ReadModel
import io.cratis.arc.authorization.AllowAnonymous
import io.cratis.arc.queries.Path

/** The conformance ledger probe; reading it does not count. */
@ReadModel
@AllowAnonymous
public data class ConformanceLedgerView(
    public val register: Int,
    public val authenticated: Int,
    public val admin: Int,
    public val echo: Int,
    public val note: Int,
    public val defaulted: Int,
    public val slot: Int,
    public val ranked: Int,
    public val live: Int,
    public val secured: Int,
    public val revisionsEvaluated: List<ConformanceRevisionEvaluated>
) {
    public companion object {
        /** Gets the current counters and guard verdicts. */
        @JvmStatic
        @Path("/api/conformance/ledger")
        public fun current(@FromServices ledger: ConformanceLedger): ConformanceLedgerView = ledger.snapshot()
    }
}
