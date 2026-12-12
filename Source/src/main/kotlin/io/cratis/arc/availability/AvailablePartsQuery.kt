// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

import io.cratis.arc.metadata.AuthorizationMetadata
import io.cratis.arc.metadata.QueryDescriptor
import io.cratis.arc.metadata.RouteOptions
import io.cratis.arc.queries.FullyQualifiedQueryName
import io.cratis.arc.queries.QueryContext
import io.cratis.arc.queries.QueryPerformer
import io.cratis.arc.queries.QueryTransportType
import io.cratis.arc.rehearsals.currentRehearsalContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import org.slf4j.LoggerFactory
import tools.jackson.databind.json.JsonMapper

/** The route clients observe to learn what is not available to them. */
public const val AVAILABILITY_ROUTE: String = "/.cratis/availability"

/**
 * The observable query behind [AVAILABILITY_ROUTE]: emits what is not available to the caller, and again each time it
 * changes and is different. `?part=<name>&arguments=<json>` asks about one part. A decision that cannot be made emits
 * nothing, so clients keep what they last knew.
 */
public class AvailablePartsQuery(private val service: AvailabilityService) : QueryPerformer {
    private val logger = LoggerFactory.getLogger(AvailablePartsQuery::class.java)
    private val mapper = JsonMapper.builder().build()

    override val descriptor: QueryDescriptor = QueryDescriptor(
        name = "AvailableParts",
        declaringTypeName = "io.cratis.arc.availability",
        returnTypeName = AvailableParts::class.java.name,
        routeOptions = RouteOptions(path = AVAILABILITY_ROUTE, transport = QueryTransportType.OBSERVABLE),
        authorization = AuthorizationMetadata(allowAnonymous = true),
        transport = QueryTransportType.OBSERVABLE
    )

    override val fullyQualifiedName: FullyQualifiedQueryName = FullyQualifiedQueryName(descriptor.fullyQualifiedName)

    override suspend fun perform(context: QueryContext): Any {
        val part = context.request.arguments["part"]?.toString()?.takeIf(String::isNotEmpty)
        val arguments = context.request.arguments["arguments"]?.toString()?.takeIf(String::isNotEmpty)?.let(::parse)
        val caller = AvailabilityCaller(context.tenantId, context.principal, emptyMap(), currentRehearsalContext())
        return callbackFlow {
            val changes = Channel<Unit>(Channel.CONFLATED)
            val handle = service.onChanged { changes.trySend(Unit) }
            changes.trySend(Unit)
            val job = launch {
                for (signal in changes) {
                    try {
                        send(AvailableParts(service.unavailable(caller, part, arguments)))
                    } catch (error: AvailabilityFailure) {
                        logger.warn("Availability could not be decided for an observer", error)
                    }
                }
            }
            awaitClose {
                handle.close()
                job.cancel()
                changes.close()
            }
        }.conflate().distinctUntilChanged()
    }

    private fun parse(json: String): Map<String, Any?>? = try {
        val node = mapper.readTree(json)
        if (node.isObject) AvailabilityManifest.plainObject(node) else null
    } catch (error: Exception) {
        null
    }
}
