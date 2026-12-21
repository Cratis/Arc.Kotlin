// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.kotlin.springboot.conformance

import io.cratis.arc.artifacts.FromServices
import io.cratis.arc.artifacts.ReadModel
import io.cratis.arc.authorization.Authorize
import io.cratis.arc.queries.Path
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** The single row of the observable query that requires an authenticated caller. */
@ReadModel
@Authorize
public data class ConformanceSecuredView(public val id: String, public val revision: Int) {
    public companion object {
        /** Records execution and returns the secured revision row. */
        @JvmStatic
        @Path("/api/conformance/secured")
        public fun securedRevisions(@FromServices ledger: ConformanceLedger): Flow<List<ConformanceSecuredView>> {
            ledger.secured()
            return MutableStateFlow(listOf(ConformanceSecuredView("secured", 0)))
        }
    }
}
