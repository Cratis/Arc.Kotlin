// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.kotlin.springboot.conformance

import io.cratis.arc.artifacts.FromServices
import io.cratis.arc.artifacts.ReadModel
import io.cratis.arc.authorization.AllowAnonymous
import io.cratis.arc.queries.Path
import kotlinx.coroutines.flow.Flow

/** The single row of the observable conformance query. */
@ReadModel
@AllowAnonymous
public data class ConformanceLiveView(public val id: String, public val revision: Int) {
    public companion object {
        /** Observes the live revision row. */
        @JvmStatic
        @Path("/api/conformance/live")
        public fun liveRevisions(@FromServices source: ConformanceLiveSource): Flow<List<ConformanceLiveView>> =
            source.observe()
    }
}
