// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.identity.IdentityClaim
import jakarta.servlet.http.HttpServletRequest
import java.time.Clock
import org.slf4j.LoggerFactory

/**
 * Establishes the identity of a request from a verified signed forwarded identity v2 envelope, as Arc on .NET builds its
 * verified caller: a bearer forwarded with the envelope becomes the caller its own [ForwardedBearerVerifier] verified;
 * otherwise only a direct browser session (no actor, no grant) is accepted, mapped through the
 * [ForwardedCallerPersonDirectory] to a persisted person, with agreeing tenant aliases and a valid scope ceiling.
 *
 * The principal carries the claims of the verified caller: `sub` (the person), `cratis:tenant`, `cratis:credential_kind`,
 * `cratis:credential_id` and one `scope` per verified scope. Legacy roles of `x-ms-client-principal` never authorize; the
 * application's roles providers and claims transformations add product roles.
 */
internal class ForwardedIdentityV2Authentication(
    private val settings: ForwardedIdentityV2Settings,
    private val verifier: ForwardedIdentityV2Verifier,
    private val persons: ForwardedCallerPersonDirectory
) {
    /** The principal of [request], whose immediate peer was an [admitted] hop, or `null` after logging the refusal. */
    fun authenticate(request: HttpServletRequest, admitted: Boolean): ArcPrincipal? {
        val snapshot = capture(request, admitted) ?: return refuse(ForwardedIdentityV2Rejection.HEADERS)
        val result = verifier.verify(settings, snapshot)
        result.rejection?.let { return refuse(it) }
        result.bearer?.let { bearer ->
            return principal(bearer.person, bearer.tenant, bearer.kind.claimValue, bearer.credentialId, bearer.scopes)
        }
        val context = result.context!!
        if (context.credentialKind == ForwardedCredentialKind.PERSONAL_ACCESS_TOKEN) return refuse(ForwardedIdentityV2Rejection.CREDENTIAL)
        if (context.credentialKind != ForwardedCredentialKind.BROWSER_SESSION || context.actor != null || context.grantId != null) {
            return refuse("unsupported-profile")
        }
        if (context.tenantTargets.any(String::isEmpty) || context.tenantTargets.distinct().size > 1) return refuse("tenant-mismatch")
        val scopes = scopes(context.tokenScope) ?: return refuse(ForwardedIdentityV2Rejection.METADATA)
        if (context.tokenClientId?.isEmpty() == true) return refuse(ForwardedIdentityV2Rejection.METADATA)
        val person = try {
            persons.find(context.issuer!!, context.subject!!)
        } catch (_: Exception) {
            null
        } ?: return refuse("missing-person")
        return principal(person, context.tenantTargets.firstOrNull(), context.credentialKind.claimValue, context.credentialId, scopes)
    }

    // An immutable snapshot of the covered headers, the signature and Authorization: each exactly once and bounded.
    private fun capture(request: HttpServletRequest, admitted: Boolean): ForwardedIdentityV2Request? {
        val rawTarget = request.requestURI?.let { path -> request.queryString?.let { "$path?$it" } ?: path } ?: return null
        val names = request.headerNames?.toList().orEmpty()
            .filter {
                ForwardedIdentityV2Headers.isCovered(it, settings.tenantHeader) ||
                    OrdinalIgnoreCase.equals(it, ForwardedIdentityV2Headers.SIGNATURE_HEADER) ||
                    OrdinalIgnoreCase.equals(it, AUTHORIZATION)
            }
            .distinctBy(OrdinalIgnoreCase::upper)
        if (names.size > MAX_NAMES) return null
        val headers = ArrayList<ForwardedIdentityV2Header>()
        for (name in names) {
            val values = request.getHeaders(name)?.toList().orEmpty()
            if (name.length > MAX_LENGTH || values.size != 1 || values[0].length > MAX_LENGTH) return null
            headers += ForwardedIdentityV2Header(name, values[0])
        }
        return ForwardedIdentityV2Request(request.method.orEmpty(), rawTarget, headers, replaySensitive = true, authenticatedHop = admitted)
    }

    private fun principal(person: String, tenant: String?, credentialKind: String, credentialId: String, scopes: Set<String>): ArcPrincipal {
        val claims = ArrayList<IdentityClaim>()
        claims += IdentityClaim(SUBJECT_CLAIM, person)
        tenant?.let { claims += IdentityClaim(TENANT_CLAIM, it) }
        claims += IdentityClaim(CREDENTIAL_KIND_CLAIM, credentialKind)
        claims += IdentityClaim(CREDENTIAL_ID_CLAIM, credentialId)
        scopes.sorted().forEach { claims += IdentityClaim(SCOPE_CLAIM, it) }
        return ArcPrincipal(person, true, emptySet(), person, claims, AUTHENTICATION_SCHEME)
    }

    private fun <T> refuse(reason: ForwardedIdentityV2Rejection): T? = refuse(reason.wire)

    private fun <T> refuse(reason: String): T? {
        logger.debug("Forwarded identity v2 refused: {}", reason)
        return null
    }

    companion object {
        /** The authentication scheme of a verified v2 caller. */
        const val AUTHENTICATION_SCHEME: String = "Cratis.VerifiedCaller"
        const val SUBJECT_CLAIM: String = "sub"
        const val TENANT_CLAIM: String = "cratis:tenant"
        const val CREDENTIAL_KIND_CLAIM: String = "cratis:credential_kind"
        const val CREDENTIAL_ID_CLAIM: String = "cratis:credential_id"
        const val SCOPE_CLAIM: String = "scope"
        private const val AUTHORIZATION = "Authorization"
        private const val MAX_NAMES = 66
        private const val MAX_LENGTH = 32768
        private val logger = LoggerFactory.getLogger(ForwardedIdentityV2Authentication::class.java)

        // A space-delimited scope ceiling of distinct visible ASCII tokens without quotes or backslashes; null when invalid.
        fun scopes(value: String?): Set<String>? {
            val tokens = value?.split(' ') ?: emptyList()
            val scopes = tokens.toCollection(LinkedHashSet())
            val valid = scopes.size == tokens.size && tokens.all { token ->
                token.isNotEmpty() && token.all { it.code in 0x21..0x7e && it != '"' && it != '\\' }
            }
            return if (valid) scopes else null
        }

        /** Builds the verification of [properties] (`cratis.arc.forwarded-identity.v2`), failing startup on invalid configuration. */
        fun from(
            properties: ArcForwardedIdentityProperties.V2,
            tenantHeader: String?,
            nonces: ForwardedIdentityNonceStore,
            bearers: ForwardedBearerVerifier?,
            persons: ForwardedCallerPersonDirectory,
            clock: Clock = Clock.systemUTC()
        ): ForwardedIdentityV2Authentication = ForwardedIdentityV2Authentication(
            settings(properties, tenantHeader),
            ForwardedIdentityV2Verifier(nonces, bearers, clock),
            persons
        )

        fun settings(properties: ArcForwardedIdentityProperties.V2, tenantHeader: String?): ForwardedIdentityV2Settings {
            val audience = properties.audience
            check(audience != null && audience.matches(Regex("^[a-z][a-z0-9]*(?:-[a-z0-9]+)*$")) && audience.length <= 64) {
                "cratis.arc.forwarded-identity.v2.audience must be the catalog slug of this resource: 1 to 64 characters matching " +
                    "^[a-z][a-z0-9]*(?:-[a-z0-9]+)*$, never the resource URL."
            }
            val realmIssuer = properties.realmIssuer
            check(!realmIssuer.isNullOrBlank()) { "cratis.arc.forwarded-identity.v2.realm-issuer is required." }
            check(properties.keys.isNotEmpty()) { "cratis.arc.forwarded-identity.v2.keys must hold at least one public key." }
            val keys = LinkedHashMap<String, ForwardedIdentityV2PublicKey>()
            properties.keys.forEachIndexed { index, key ->
                val id = key.keyId
                check(id != null && ForwardedIdentityV2Envelope.isKeyId(id)) {
                    "cratis.arc.forwarded-identity.v2.keys[$index].key-id must match [A-Za-z0-9_-]{1,64}."
                }
                val publicKey = try {
                    ForwardedIdentityV2PublicKey.fromPem(id, key.publicKeyPem)
                } catch (error: IllegalArgumentException) {
                    throw IllegalStateException("cratis.arc.forwarded-identity.v2.keys[$index].public-key-pem: ${error.message}")
                }
                check(keys.put(id, publicKey) == null) { "cratis.arc.forwarded-identity.v2.keys holds the key id '$id' more than once." }
            }
            return ForwardedIdentityV2Settings(audience, realmIssuer, tenantHeader, keys)
        }
    }
}

private val ForwardedBearerKind.claimValue: String
    get() = when (this) {
        ForwardedBearerKind.PERSONAL_ACCESS_TOKEN -> ForwardedCredentialKind.PERSONAL_ACCESS_TOKEN.claimValue
        ForwardedBearerKind.OAUTH -> ForwardedCredentialKind.OAUTH_GRANT.claimValue
    }
