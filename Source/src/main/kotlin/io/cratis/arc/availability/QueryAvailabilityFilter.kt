// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

import io.cratis.arc.queries.AuthorizationQueryFilter
import io.cratis.arc.queries.QueryContext
import io.cratis.arc.rehearsals.currentRehearsalContext
import io.cratis.arc.results.QueryResult
import org.slf4j.LoggerFactory

private const val RETRY_MESSAGE = "The availability could not be decided. Try again."

/** Refuses a query that is not available to the caller, before authorization, validation and the performer. */
public class QueryAvailabilityFilter(private val service: AvailabilityService) : AuthorizationQueryFilter {
    private val logger = LoggerFactory.getLogger(QueryAvailabilityFilter::class.java)

    override suspend fun execute(context: QueryContext): QueryResult<*> {
        val part = service.partOfQuery(context.queryName.value) ?: return QueryResult.success<Any?>(context.correlationId)
        val decision = try {
            service.decide(AvailabilityCaller(context.tenantId, context.principal, emptyMap(), currentRehearsalContext()), part, context.request.arguments)
        } catch (error: AvailabilityFailure) {
            logger.warn("Availability of {} could not be decided", part.name, error)
            return QueryResult.retryable<Any?>(context.correlationId, RETRY_MESSAGE)
        }
        return if (decision.isAvailable) {
            QueryResult.success<Any?>(context.correlationId)
        } else {
            logger.debug("{} is not available ({})", part.name, decision.causes.ifEmpty { listOf(decision.reason) }.joinToString("; "))
            QueryResult.unauthorized<Any?>(context.correlationId, decision.reason)
        }
    }
}
