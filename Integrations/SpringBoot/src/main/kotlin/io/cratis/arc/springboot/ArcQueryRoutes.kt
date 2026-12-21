// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.metadata.ApiEndpointOptions
import io.cratis.arc.metadata.EndpointRouteHelper
import io.cratis.arc.queries.QueryPerformer

/** Resolves routes against all queries, even when a transport hosts only a subset of them. */
internal fun queryRoutes(performers: List<QueryPerformer>, options: ApiEndpointOptions): List<Pair<QueryPerformer, String>> {
    fun namespace(performer: QueryPerformer) =
        performer.descriptor.location.drop(options.segmentsToSkipForRoute).joinToString(".")

    val namespaceCounts = performers.groupingBy(::namespace).eachCount()
    return performers.map { performer ->
        performer to EndpointRouteHelper.queryRoute(performer.descriptor, options, (namespaceCounts[namespace(performer)] ?: 0) > 1)
    }
}
