// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.kotlin.springboot.conformance

import io.cratis.arc.artifacts.FromServices
import io.cratis.arc.artifacts.ReadModel
import io.cratis.arc.authorization.AllowAnonymous
import io.cratis.arc.queries.Path

/** A row from the fixed data set used to check paging and sorting. */
@ReadModel
@AllowAnonymous
public data class ConformanceRankedView(public val id: String, public val title: String, public val rank: Int) {
    public companion object {
        /** Returns rows in declaration order so the query pipeline can sort and page them. */
        @JvmStatic
        @Path("/api/conformance/ranked")
        public fun rankedRows(@FromServices ledger: ConformanceLedger): List<ConformanceRankedView> {
            ledger.ranked()
            return listOf(
                ConformanceRankedView("d", "Dogwood", 20),
                ConformanceRankedView("a", "Aspen", 30),
                ConformanceRankedView("e", "Elm", 40),
                ConformanceRankedView("b", "Birch", 10),
                ConformanceRankedView("c", "Cedar", 50)
            )
        }
    }
}
