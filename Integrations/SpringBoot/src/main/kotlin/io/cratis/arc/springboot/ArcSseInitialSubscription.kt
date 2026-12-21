// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.queries.FullyQualifiedQueryName
import io.cratis.arc.queries.ObservableQuerySSESubscribeRequest
import io.cratis.arc.queries.ObservableQuerySubscriptionRequest
import io.cratis.arc.queries.ObservableQuerySubscriptionRevision
import io.cratis.arc.queries.QueryCallerIdentity
import io.cratis.arc.queries.QueryPerformer
import io.cratis.arc.queries.QueryPerformerRegistry
import jakarta.servlet.http.HttpServletRequest
import java.net.IDN
import java.net.InetAddress
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Base64
import tools.jackson.core.JacksonException
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper

internal const val INITIAL_SSE_SUBSCRIPTION_PARAMETER = "subscribe"
internal const val MAXIMUM_INITIAL_SUBSCRIPTION_LENGTH = 4 * 1024

internal fun Array<String>.exceedsInitialSubscriptionLimit(): Boolean =
    sumOf { it.length.toLong() } + size - 1 > MAXIMUM_INITIAL_SUBSCRIPTION_LENGTH

internal fun HttpServletRequest.trustsInitialSubscription(allowedOrigins: List<String>): Boolean {
    val origin = combinedHeader("Origin")
    if (origin == null) return !hasCrossSiteFetchMetadata()

    if (allowedOrigins.any { it.trim() == "*" }) return true
    val normalized = normalizeOrigin(origin) ?: return false
    if (allowedOrigins.any { normalizeOrigin(it.trim()) == normalized }) return true

    val host = combinedHeader("Host")?.trim()?.takeUnless(String::isEmpty) ?: return false
    val scheme = if (isSecure) "https" else "http"
    return normalizeOrigin("$scheme://$host") == normalized
}

private fun HttpServletRequest.hasCrossSiteFetchMetadata(): Boolean =
    getHeaders("Sec-Fetch-Site")?.asSequence()
        ?.flatMap { it.splitToSequence(',') }
        ?.any { it.trim().equals("cross-site", ignoreCase = true) } == true

private fun HttpServletRequest.combinedHeader(name: String): String? =
    getHeaders(name)?.takeIf { it.hasMoreElements() }?.asSequence()?.joinToString(",")

private data class SseOrigin(val scheme: String, val host: String, val port: Int)

private fun normalizeOrigin(value: String): SseOrigin? {
    if (value.any { it.isWhitespace() || it == ',' }) return null
    val uri = try { URI.create(value) } catch (_: IllegalArgumentException) { return null }
    val scheme = uri.scheme?.lowercase()
    val defaultPort = when (scheme) {
        "http" -> 80
        "https" -> 443
        else -> return null
    }
    if (!uri.isOrigin()) return null
    val authority = uri.rawAuthority ?: return null
    if ('@' in authority) return null
    val hostEnd = if (authority.startsWith('[')) authority.indexOf(']') + 1 else authority.indexOf(':')
    val host = if (hostEnd < 0) authority else authority.substring(0, hostEnd)
    val port = originPort(authority.substring(host.length), defaultPort) ?: return null
    return SseOrigin(scheme, normalizeOriginHost(host) ?: return null, port)
}

private fun URI.isOrigin(): Boolean = rawQuery == null && rawFragment == null && (rawPath == "" || rawPath == "/")

private fun originPort(suffix: String, defaultPort: Int): Int? {
    if (suffix.isEmpty() || suffix == ":") return defaultPort
    val digits = suffix.removePrefix(":")
    if (digits == suffix || digits.any { it !in '0'..'9' }) return null
    return digits.toIntOrNull()?.takeIf { it in 0..65535 }
}

private fun normalizeOriginHost(host: String): String? {
    if (host.startsWith('[')) {
        // URI has already validated the IPv6 literal. Parse only the literal (no DNS), retaining any scope.
        val address = host.removeSurrounding("[", "]")
        val literal = address.substringBefore('%')
        val scope = address.removePrefix(literal)
        return runCatching { "[${InetAddress.getByName(literal).hostAddress}$scope]" }.getOrNull()
    }
    val lower = Normalizer.normalize(host.lowercase(), Normalizer.Form.NFC)
    val ascii = if (lower.all { it.code < 128 }) lower else runCatching {
        IDN.toASCII(lower).takeIf { IDN.toUnicode(it) == lower }
    }.getOrNull() ?: return null // Do not trust lossy IDNA mappings between distinct browser origins.
    return ascii.takeIf(ORIGIN_HOST::matches)
}

private val ORIGIN_HOST = Regex("[a-z0-9_-]+(?:\\.[a-z0-9_-]+)*\\.?")

internal fun ObjectMapper.readInitialSseSubscriptionTree(encoded: String): JsonNode? {
    // The body can include sensitive arguments: do not log decoding or deserialization exceptions.
    return try {
        val json = decodeBase64Url(encoded) ?: return null
        reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(json)
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: CharacterCodingException) {
        null
    } catch (_: JacksonException) {
        null
    }
}

internal fun JsonNode.initialSseCallerIdentityPerformer(performers: QueryPerformerRegistry): QueryPerformer? =
    initialSseSubscriptionQueryName()?.let { performers.find(FullyQualifiedQueryName(it)) }
        ?.takeIf { QueryCallerIdentity.isDeclaredBy(it.descriptor) }

private fun JsonNode.initialSseSubscriptionQueryName(): String? =
    path("request").path("queryName").nonBlankString()

// Non-string nodes and out-of-range revisions are malformed input (400), never an exception (500).
private fun JsonNode.nonBlankString(): String? = takeIf(JsonNode::isString)?.stringValue()?.takeUnless(String::isBlank)

internal fun ObjectMapper.decodeInitialSseSubscription(body: JsonNode, connectionId: String): ObservableQuerySSESubscribeRequest? {
    val queryId = body.path("queryId").nonBlankString() ?: return null
    val queryName = body.initialSseSubscriptionQueryName() ?: return null
    val revision = body.path("revision").takeUnless { it.isMissingNode || it.isNull }
    val revisionValue = revision?.readRevision()
    if (revision != null && revisionValue == null) return null
    val request = readSubscriptionRequest(body.path("request")) ?: return null
    // Do not execute a different query from the one identified before binding.
    if (request.queryName != queryName) return null
    return ObservableQuerySSESubscribeRequest(connectionId, queryId, request, revisionValue)
}

private fun JsonNode.readRevision(): Long? =
    takeIf { it.isIntegralNumber && it.canConvertToLong() }?.longValue()?.takeIf(ObservableQuerySubscriptionRevision::isValid)

private fun ObjectMapper.readSubscriptionRequest(request: JsonNode): ObservableQuerySubscriptionRequest? = try {
    treeToValue(request, ObservableQuerySubscriptionRequest::class.java)
} catch (_: IllegalArgumentException) {
    null
} catch (_: JacksonException) {
    null
}

private fun decodeBase64Url(encoded: String): String? {
    val token = encoded.filterNot { it == ' ' || it == '\t' || it == '\r' || it == '\n' }
    val digits = token.trimEnd('=')
    val padding = (4 - digits.length % 4) % 4
    if (token.length - digits.length > padding) return null
    val bytes = Base64.getUrlDecoder().decode(digits)
    if (Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) != digits) return null
    return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
}
