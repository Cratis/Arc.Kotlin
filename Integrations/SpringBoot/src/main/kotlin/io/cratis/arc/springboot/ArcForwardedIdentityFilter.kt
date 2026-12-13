// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.identity.IdentityClaim
import io.cratis.arc.rehearsals.ForwardedRehearsalProof
import jakarta.servlet.Filter
import jakarta.servlet.FilterChain
import jakarta.servlet.ServletRequest
import jakarta.servlet.ServletResponse
import jakarta.servlet.http.HttpServletRequest
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import org.slf4j.LoggerFactory
import tools.jackson.core.StreamReadConstraints
import tools.jackson.core.StreamReadFeature
import tools.jackson.core.json.JsonFactory
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/** Request attributes the forwarded-identity filter sets. */
internal object ArcForwardedIdentityAttributes {
    /** Whether the filter already decided the request, so an asynchronous dispatch never reserves a nonce again. */
    val DECIDED: String = "${ArcForwardedIdentityAttributes::class.java.name}.decided"

    /** The [ForwardedRehearsalProof] of a request verified under a v3 proof. */
    val REHEARSAL_PROOF: String = "${ArcForwardedIdentityAttributes::class.java.name}.rehearsalProof"
}

/**
 * Establishes the identity of a request from the AuthProxy signed forwarded identity, and records what a v3 proof covers
 * of the rehearsal. There is no unsigned fallback: a request carrying forwarded-identity headers that do not verify gets no
 * identity from them, and is otherwise handled as it would be without them. Requests on behalf of another identity are not
 * supported and never get an identity.
 */
internal class ArcForwardedIdentityFilter(
    private val verifier: ForwardedIdentityVerifier
) : Filter {
    override fun doFilter(request: ServletRequest, response: ServletResponse, chain: FilterChain) {
        val httpRequest = request as? HttpServletRequest
        if (httpRequest != null && httpRequest.getAttribute(ArcForwardedIdentityAttributes.DECIDED) == null) {
            httpRequest.setAttribute(ArcForwardedIdentityAttributes.DECIDED, true)
            authenticate(httpRequest)
        }
        chain.doFilter(request, response)
    }

    private fun authenticate(request: HttpServletRequest) {
        val headers = observedHeaders(request)
        if (!verifier.hasCredential(headers)) return
        val rawTarget = request.requestURI?.let { path -> request.queryString?.let { "$path?$it" } ?: path }
        val candidate = verifier.verify(request.method.orEmpty(), rawTarget, headers)
        if (candidate == null) {
            logger.info("forwarded-identity-rejected")
            return
        }
        if (candidate.headers.keys.any { it.startsWith(ON_BEHALF_HEADER_PREFIX) }) {
            logger.info("forwarded-identity-invalid-actor")
            return
        }
        val principal = ForwardedClientPrincipal.read(candidate.headers) ?: run {
            logger.info("forwarded-identity-rejected")
            return
        }
        if (!verifier.reserve(candidate)) {
            logger.info("forwarded-identity-rejected")
            return
        }
        request.setAttribute(ArcAuthenticationAttributes.PRINCIPAL, principal)
        if (candidate.envelope.coversRehearsal) {
            fun value(name: String) = candidate.headers[name]?.takeIf(String::isNotEmpty)
            request.setAttribute(
                ArcForwardedIdentityAttributes.REHEARSAL_PROOF,
                ForwardedRehearsalProof(value(REHEARSAL_HEADER), value(AVAILABILITY_OVERRIDES_HEADER), value(AVAILABILITY_OVERRIDE_PERMISSION_HEADER))
            )
        }
    }

    // Every observed value of every header by lowercase name; names differing only in case are one header.
    private fun observedHeaders(request: HttpServletRequest): Map<String, List<String>> {
        val headers = LinkedHashMap<String, MutableList<String>>()
        val names = request.headerNames?.toList().orEmpty()
        names.map { it.lowercase(Locale.ROOT) }.distinct().forEach { name ->
            headers[name] = request.getHeaders(name)?.toList().orEmpty().toMutableList()
        }
        return headers
    }

    private companion object {
        val logger = LoggerFactory.getLogger(ArcForwardedIdentityFilter::class.java)
    }
}

/** Reads the `x-ms-client-principal` of a verified request into an [ArcPrincipal], as Arc on .NET builds its claims. */
internal object ForwardedClientPrincipal {
    const val AUTHENTICATION_SCHEME: String = "MicrosoftIdentityPlatform"
    private const val PROVIDER = "urn:cratis:arc:identity:provider"
    private const val NAME_IDENTIFIER = "http://schemas.xmlsoap.org/ws/2005/05/identity/claims/nameidentifier"
    private const val NAME = "http://schemas.xmlsoap.org/ws/2005/05/identity/claims/name"
    private const val ROLE = "http://schemas.microsoft.com/ws/2008/06/identity/claims/role"
    private const val MAX_DECODED_BYTES = 24576

    private val mapper = JsonMapper.builder(
        JsonFactory.builder()
            .streamReadConstraints(
                StreamReadConstraints.builder()
                    .maxNestingDepth(4).maxDocumentLength(MAX_DECODED_BYTES.toLong()).maxStringLength(8192).maxNameLength(256).build()
            )
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION)
            .build()
    ).build()

    /** The principal the covered [headers] represent, or `null` when they do not hold a valid one bound to its identifier. */
    fun read(headers: Map<String, String>): ArcPrincipal? {
        val root = parse(headers[CLIENT_PRINCIPAL_HEADER] ?: return null) ?: return null
        val subject = ForwardedIdentityVerifier.decodeHeaderValue(headers[CLIENT_PRINCIPAL_ID_HEADER] ?: return null) ?: return null
        val userId = root.get("userId")?.takeIf(JsonNode::isString)?.stringValue()
        val userDetails = root.get("userDetails")?.takeIf(JsonNode::isString)?.stringValue() ?: return null
        val provider = root.get("identityProvider")?.takeIf(JsonNode::isString)?.stringValue()
        val claimsNode = root.get("claims")?.takeIf(JsonNode::isArray) ?: return null
        val rolesNode = root.get("userRoles")?.takeIf(JsonNode::isArray) ?: return null
        if (userId.isNullOrBlank() || subject.isBlank() || userId != subject) return null

        val claims = ArrayList<IdentityClaim>()
        for (entry in claimsNode) {
            val type = entry.get("typ")?.takeIf(JsonNode::isString)?.stringValue()
            val value = entry.get("val")?.takeIf(JsonNode::isString)?.stringValue()
            if (type.isNullOrEmpty() || value == null) return null
            if (type == NAME_IDENTIFIER || type == "sub" || type.equals(PROVIDER, ignoreCase = true)) continue
            claims += IdentityClaim(type, value)
        }
        val userRoles = ArrayList<String>()
        for (role in rolesNode) {
            if (!role.isString) return null
            userRoles += role.stringValue()
        }
        claims += IdentityClaim(NAME, userDetails)
        claims += IdentityClaim(NAME_IDENTIFIER, subject)
        claims += IdentityClaim("sub", subject)
        if (!provider.isNullOrBlank()) claims += IdentityClaim(PROVIDER, provider)
        userRoles.forEach { claims += IdentityClaim(ROLE, it) }
        val roles = claims.filter { it.type == ROLE }.map(IdentityClaim::value).toCollection(LinkedHashSet())
        return ArcPrincipal(userDetails, true, roles, subject, claims, AUTHENTICATION_SCHEME)
    }

    private fun parse(header: String): JsonNode? = try {
        val bytes = Base64.getDecoder().decode(header)
        if (bytes.size > MAX_DECODED_BYTES) {
            null
        } else {
            val json = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
            mapper.readTree(json)?.takeIf(JsonNode::isObject)
        }
    } catch (_: Exception) {
        // Parser causes and offsets are deliberately discarded; they could echo principal data.
        null
    }
}
