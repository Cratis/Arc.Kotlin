// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.queries.FullyQualifiedQueryName
import io.cratis.arc.queries.QueryCallerIdentity
import io.cratis.arc.queries.QueryPerformer
import io.cratis.arc.queries.QueryPerformerRegistry
import jakarta.servlet.http.HttpServletRequest
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper

/** Shares the bounded subscribe body between authentication, async redispatches and the SSE handler. */
internal fun HttpServletRequest.sseSubscribeBody(objectMapper: ObjectMapper, maximumBytes: Long): JsonNode? {
    (getAttribute(SSE_SUBSCRIBE_BODY_ATTRIBUTE) as? CachedSseSubscribeBody)?.let { return it.tree }
    val tree = try {
        val bytes = boundedRequestBody(this, maximumBytes).use { it.readAllBytes() }
        objectMapper.readValue(bytes, JsonNode::class.java)?.takeIf(JsonNode::isObject)
    } catch (exception: ArcRequestBodyTooLargeException) {
        throw exception
    } catch (_: Exception) {
        null
    }
    setAttribute(SSE_SUBSCRIBE_BODY_ATTRIBUTE, CachedSseSubscribeBody(tree))
    return tree
}

internal fun JsonNode.sseSubscribeCallerIdentityPerformer(performers: QueryPerformerRegistry): QueryPerformer? =
    path("request").path("queryName").asString("").takeUnless(String::isBlank)
        ?.let { performers.find(FullyQualifiedQueryName(it)) }
        ?.takeIf { QueryCallerIdentity.isDeclaredBy(it.descriptor) }

private data class CachedSseSubscribeBody(val tree: JsonNode?)
private const val SSE_SUBSCRIBE_BODY_ATTRIBUTE = "io.cratis.arc.springboot.sseSubscribeBody"
