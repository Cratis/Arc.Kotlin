// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.kotlin.springboot.conformance

import io.cratis.arc.artifacts.FromServices
import io.cratis.arc.artifacts.ReadModel
import io.cratis.arc.authorization.AllowAnonymous
import io.cratis.arc.queries.Path
import kotlinx.coroutines.flow.Flow

/** The single row of the guarded observable conformance query. */
@ReadModel
@AllowAnonymous
public data class ConformanceGuardedView(public val id: String, public val revision: Int) {
    public companion object {
        /** Observes the guarded revision row. */
        @JvmStatic
        @Path("/api/conformance/guarded")
        public fun guardedRevisions(@FromServices source: ConformanceGuardedSource): Flow<List<ConformanceGuardedView>> =
            source.observe()
    }
}
