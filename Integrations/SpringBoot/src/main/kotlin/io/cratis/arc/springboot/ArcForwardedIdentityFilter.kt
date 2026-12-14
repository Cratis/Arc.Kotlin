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
import java.util.concurrent.atomic.AtomicBoolean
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

    /** The [ArcPrincipal] the forwarded identity of the request established. */
    val PRINCIPAL: String = "${ArcForwardedIdentityAttributes::class.java.name}.principal"
}

/**
 * Establishes the identity of a request from the AuthProxy signed forwarded identity, and records what a v3 proof covers
 * of the rehearsal. There is no unsigned fallback: a request carrying forwarded-identity headers that do not verify gets no
 * identity from them, and is otherwise handled as it would be without them.
 *
 * With client-certificate admission required ([hop]), forwarded identity is accepted only from an admitted forwarding hop.
 * A `v2.` envelope is verified by the signed forwarded identity v2 ([v2]), which always requires an admitted hop; `v1.` and
 * `v3.` envelopes by [verifier], when configured.
 *
 * A request on behalf of another user, an AuthProxy on-behalf session, gets an identity only when on-behalf forwarding is
 * enabled ([onBehalfOf]) and its RS256 assertion verifies against the signed headers: the represented user is the
 * principal and the actor acts on its behalf. Such a request runs in the rehearsal its session is pinned to, without
 * availability overrides.
 */
internal class ArcForwardedIdentityFilter(
    private val verifier: ForwardedIdentityVerifier?,
    private val onBehalfOf: OnBehalfOfVerifier? = null,
    private val tenantHeader: String? = null,
    private val hop: ForwardedIdentityHop = ForwardedIdentityHop(ForwardedIdentityClientCertificateSettings.NOT_REQUIRED),
    private val v2: ForwardedIdentityV2Authentication? = null
) : Filter {
    private val tenantHeaderName = tenantHeader?.lowercase(Locale.ROOT)

    override fun doFilter(request: ServletRequest, response: ServletResponse, chain: FilterChain) {
        (request as? HttpServletRequest)?.let(::establish)
        chain.doFilter(request, response)
    }

    /**
     * Decides the forwarded identity of [request] once, however often it is asked (a Spring Security chain and the
     * servlet filter, or an asynchronous dispatch), and returns the principal it established, if any.
     */
    fun establish(request: HttpServletRequest): ArcPrincipal? {
        if (request.getAttribute(ArcForwardedIdentityAttributes.DECIDED) == null) {
            request.setAttribute(ArcForwardedIdentityAttributes.DECIDED, true)
            authenticate(request)
        }
        return request.getAttribute(ArcForwardedIdentityAttributes.PRINCIPAL) as? ArcPrincipal
    }

    private fun authenticate(request: HttpServletRequest) {
        val headers = observedHeaders(request)
        if (!hasCredential(headers)) return
        val admission = hop.admit(request)
        if (admission != ForwardedIdentityHopAdmission.NOT_REQUIRED && admission != ForwardedIdentityHopAdmission.AUTHENTICATED) {
            hop.report(admission, request)
            return
        }
        val signature = headers[FORWARDED_IDENTITY_SIGNATURE_HEADER]
        if (v2 != null && (verifier == null || signature?.singleOrNull()?.startsWith("v2.") != false)) {
            v2.authenticate(request, admission == ForwardedIdentityHopAdmission.AUTHENTICATED)?.let { accept(request, it) }
            return
        }
        if (verifier == null) {
            logger.info("forwarded-identity-rejected")
            return
        }
        authenticateSigned(request, verifier, headers)
    }

    private fun authenticateSigned(request: HttpServletRequest, verifier: ForwardedIdentityVerifier, headers: Map<String, List<String>>) {
        val rawTarget = request.requestURI?.let { path -> request.queryString?.let { "$path?$it" } ?: path }
        val candidate = verifier.verify(request.method.orEmpty(), rawTarget, headers)
        if (candidate == null) {
            logger.info("forwarded-identity-rejected")
            return
        }
        val represented = ForwardedClientPrincipal.read(candidate.headers) ?: run {
            logger.info("forwarded-identity-rejected")
            return
        }
        val onBehalf = candidate.headers.keys.any { it.startsWith(ON_BEHALF_HEADER_PREFIX) }
        var assertion: OnBehalfOfAssertion? = null
        var principal = represented
        if (onBehalf) {
            val attached = attachActor(request, candidate, represented) ?: return
            assertion = attached.first
            principal = attached.second
        }
        if (!verifier.reserve(candidate)) {
            logger.info("forwarded-identity-rejected")
            return
        }
        if (assertion != null && onBehalfOf?.record(assertion) != true) {
            rejectOnBehalf<Unit>(OnBehalfOfFailures.REPLAYED)
            return
        }
        accept(request, principal)
        if (candidate.envelope.coversRehearsal) {
            fun value(name: String) = candidate.headers[name]?.takeIf(String::isNotEmpty)
            // An on-behalf session runs in the rehearsal it is pinned to; AuthProxy forwards no overrides with it.
            val overrides = if (onBehalf) null else value(AVAILABILITY_OVERRIDES_HEADER)
            request.setAttribute(
                ArcForwardedIdentityAttributes.REHEARSAL_PROOF,
                ForwardedRehearsalProof(value(REHEARSAL_HEADER), overrides, value(AVAILABILITY_OVERRIDE_PERMISSION_HEADER))
            )
        }
    }

    private fun accept(request: HttpServletRequest, principal: ArcPrincipal) {
        request.setAttribute(ArcAuthenticationAttributes.PRINCIPAL, principal)
        request.setAttribute(ArcForwardedIdentityAttributes.PRINCIPAL, principal)
    }

    // Verifies the on-behalf forward of a verified candidate and attaches its actor; null after logging a rejection.
    private fun attachActor(
        request: HttpServletRequest,
        candidate: ForwardedIdentityCandidate,
        represented: ArcPrincipal
    ): Pair<OnBehalfOfAssertion, ArcPrincipal>? {
        val verifier = onBehalfOf ?: return rejectOnBehalf(OnBehalfOfFailures.NOT_ENABLED)
        val forward = OnBehalfOfForward(
            principal = candidate.headers[CLIENT_PRINCIPAL_HEADER].orEmpty(),
            principalId = candidate.headers[CLIENT_PRINCIPAL_ID_HEADER].orEmpty(),
            actor = candidate.headers[ON_BEHALF_ACTOR_HEADER],
            assertion = candidate.headers[ON_BEHALF_ASSERTION_HEADER],
            // The tenant Arc resolves comes from the request, covered by the envelope or not, so the assertion is checked
            // against every value the request carries; a repeated header never matches.
            tenant = tenantHeaderName?.let { name -> request.getHeaders(name)?.toList()?.joinToString(",")?.takeIf(String::isNotEmpty) },
            method = request.method.orEmpty(),
            path = request.requestURI.orEmpty()
        )
        val verification = verifier.verify(forward, represented.id)
        val assertion = verification.assertion ?: return rejectOnBehalf(verification.failure ?: OnBehalfOfFailures.MALFORMED_ASSERTION)
        val actor = ForwardedClientPrincipal.readActor(forward.actor.orEmpty()) ?: return rejectOnBehalf(OnBehalfOfFailures.INVALID_ACTOR)
        if (actor.id != assertion.actorSubject) return rejectOnBehalf(OnBehalfOfFailures.ACTOR_MISMATCH)
        if (actor.id == represented.id) return rejectOnBehalf(OnBehalfOfFailures.ACTOR_IS_REPRESENTED_USER)
        return assertion to represented.withActor(actor)
    }

    // The first rejected forward in a process is a warning; later ones are debug, so forged headers cannot flood the logs.
    private fun <T> rejectOnBehalf(reason: String): T? {
        if (onBehalfRejected.compareAndSet(false, true)) {
            logger.warn("forwarded-identity-on-behalf-rejected: {}", reason)
        } else {
            logger.debug("forwarded-identity-on-behalf-rejected: {}", reason)
        }
        return null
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
        val onBehalfRejected = AtomicBoolean()

        // A forwarded-identity credential: the signature, a principal header or an on-behalf header.
        fun hasCredential(headers: Map<String, List<String>>): Boolean = headers.keys.any { name ->
            name == FORWARDED_IDENTITY_SIGNATURE_HEADER || name.startsWith(CLIENT_PRINCIPAL_HEADER) || name.startsWith(ON_BEHALF_HEADER_PREFIX)
        }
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
        if (userId.isNullOrBlank() || subject.isBlank() || userId != subject) return null
        return principalOf(root, subject, strict = true)
    }

    /**
     * The actor the `x-cratis-on-behalf-actor` [header] holds, a client principal of the same shape, or `null` when it
     * has no `userId`. Its roles never authorize the request.
     */
    fun readActor(header: String): ArcPrincipal? {
        val root = parse(header) ?: return null
        val userId = root.get("userId")?.takeIf(JsonNode::isString)?.stringValue()
        if (userId.isNullOrBlank()) return null
        return principalOf(root, userId, strict = false)
    }

    // A strict principal needs userDetails, claims and roles, as the represented user does; an actor may leave them out.
    private fun principalOf(root: JsonNode, subject: String, strict: Boolean): ArcPrincipal? {
        val userDetails = root.get("userDetails")?.takeIf(JsonNode::isString)?.stringValue()
        val provider = root.get("identityProvider")?.takeIf(JsonNode::isString)?.stringValue()
        val claimsNode = root.get("claims")?.takeIf(JsonNode::isArray)
        val rolesNode = root.get("userRoles")?.takeIf(JsonNode::isArray)
        if (strict && (userDetails == null || claimsNode == null || rolesNode == null)) return null

        val claims = ArrayList<IdentityClaim>()
        for (entry in claimsNode.orEmpty()) {
            val type = entry.get("typ")?.takeIf(JsonNode::isString)?.stringValue()
            val value = entry.get("val")?.takeIf(JsonNode::isString)?.stringValue()
            if (type.isNullOrEmpty() || value == null) return null
            if (type == NAME_IDENTIFIER || type == "sub" || type.equals(PROVIDER, ignoreCase = true)) continue
            claims += IdentityClaim(type, value)
        }
        val userRoles = ArrayList<String>()
        for (role in rolesNode.orEmpty()) {
            if (!role.isString) return null
            userRoles += role.stringValue()
        }
        userDetails?.let { claims += IdentityClaim(NAME, it) }
        claims += IdentityClaim(NAME_IDENTIFIER, subject)
        claims += IdentityClaim("sub", subject)
        if (!provider.isNullOrBlank()) claims += IdentityClaim(PROVIDER, provider)
        userRoles.forEach { claims += IdentityClaim(ROLE, it) }
        val roles = claims.filter { it.type == ROLE }.map(IdentityClaim::value).toCollection(LinkedHashSet())
        return ArcPrincipal(userDetails ?: subject, true, roles, subject, claims, AUTHENTICATION_SCHEME)
    }

    private fun JsonNode?.orEmpty(): Iterable<JsonNode> = this ?: emptyList()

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
