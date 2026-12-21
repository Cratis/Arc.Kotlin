// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.kotlin.springboot.conformance

import io.cratis.arc.artifacts.FromServices
import io.cratis.arc.artifacts.ReadModel
import io.cratis.arc.authorization.AllowAnonymous
import io.cratis.arc.queries.Path

/** Echoes an integer query argument, so argument conversion is observable. */
@ReadModel
@AllowAnonymous
public data class ConformanceEcho(public val value: Int) {
    public companion object {
        /** Echoes [value] as a one-item list, which keeps paging legal. */
        @JvmStatic
        @Path("/api/conformance/echo")
        public fun values(value: Int, @FromServices ledger: ConformanceLedger): List<ConformanceEcho> {
            ledger.echo()
            return listOf(ConformanceEcho(value))
        }
    }
}
