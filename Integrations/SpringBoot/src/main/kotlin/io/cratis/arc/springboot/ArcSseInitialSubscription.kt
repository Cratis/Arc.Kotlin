// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.queries.ObservableQuerySSESubscribeRequest
import io.cratis.arc.queries.ObservableQuerySubscriptionRequest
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
import tools.jackson.databind.ObjectMapper

internal const val MAXIMUM_INITIAL_SUBSCRIPTION_LENGTH = 4 * 1024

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

internal fun ObjectMapper.readInitialSseSubscription(encoded: String, connectionId: String): ObservableQuerySSESubscribeRequest? {
    // The body can include sensitive arguments: do not log decoding or deserialization exceptions.
    try {
        val json = decodeBase64Url(encoded) ?: return null
        val body = reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(json)
        val queryId = body.path("queryId").stringValue()?.takeUnless(String::isBlank) ?: return null
        val request = body.path("request")
        if (request.path("queryName").stringValue().isNullOrBlank()) return null
        val revision = body.path("revision").takeUnless { it.isMissingNode || it.isNull }
        val revisionValue = revision?.takeIf { it.isIntegralNumber && it.canConvertToLong() }?.longValue()
        if (revision != null && revisionValue == null) return null
        return ObservableQuerySSESubscribeRequest(
            connectionId, queryId, treeToValue(request, ObservableQuerySubscriptionRequest::class.java), revisionValue
        )
    } catch (_: IllegalArgumentException) {
        return null
    } catch (_: CharacterCodingException) {
        return null
    } catch (_: JacksonException) {
        return null
    }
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
