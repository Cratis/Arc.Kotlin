// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest

/** The caller a verified v2 envelope becomes, by credential profile, as Arc on .NET builds it. */
class ArcForwardedIdentityV2AuthenticationTests {
    private val now = Instant.now().epochSecond
    private val properties = ArcForwardedIdentityProperties.V2().apply {
        audience = ForwardedIdentityV2Signer.AUDIENCE
        realmIssuer = ForwardedIdentityV2Signer.REALM_ISSUER
        keys = listOf(ArcForwardedIdentityProperties.PublicKey().apply {
            keyId = ForwardedIdentityV2Signer.KEY_ID
            publicKeyPem = ForwardedIdentityV2Signer.publicKeyPem
        })
    }
    private var asked: ForwardedBearerKind? = null
    private val bearers = ForwardedBearerVerifier { kind, _ ->
        asked = kind
        VerifiedForwardedBearer(kind, ForwardedIdentityV2Signer.REALM_ISSUER, ForwardedIdentityV2Signer.SUBJECT, "person-1", "grant-credential", setOf("api"), "tenant-1")
    }
    private val authentication = ForwardedIdentityV2Authentication.from(
        properties,
        "x-example-tenant",
        ProcessLocalForwardedIdentityNonceStore(),
        bearers,
        { _, _ -> "person-1" }
    )

    private fun authenticate(headers: Map<String, String>, authorization: String? = null) = authentication.authenticate(
        MockHttpServletRequest("GET", "/api/things").also { request ->
            headers.forEach(request::addHeader)
            authorization?.let { request.addHeader("Authorization", it) }
            request.addHeader(ForwardedIdentityV2Headers.SIGNATURE_HEADER, ForwardedIdentityV2Signer.envelope("GET", "/api/things", headers, now, "x-example-tenant"))
        },
        admitted = true
    )

    private fun claims(headers: Map<String, String>, authorization: String? = null) =
        authenticate(headers, authorization)?.claims?.map { "${it.type}=${it.value}" }

    private fun hash(token: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(token.toByteArray()))

    @Test
    fun `a direct browser session is the person with the verified caller claims`() {
        val headers = ForwardedIdentityV2Signer.browserSession(now) + mapOf("x-cratis-tenant-id" to "tenant-1", "x-example-tenant" to "tenant-1")
        assertEquals(
            listOf(
                "sub=person-1", "cratis:tenant=tenant-1", "cratis:credential_kind=BrowserSession", "cratis:credential_id=credential-test",
                "scope=example:read", "scope=example:write"
            ),
            claims(headers)
        )
    }

    @Test
    fun `a bound OAuth bearer is the caller its own verifier establishes`() {
        val token = "oauth-access-token"
        val headers = ForwardedIdentityV2Signer.browserSession(now) +
            mapOf("x-cratis-credential-kind" to "oauth-grant", "x-cratis-forwarded-token-sha256" to hash(token))
        assertEquals(
            listOf("sub=person-1", "cratis:tenant=tenant-1", "cratis:credential_kind=OAuthGrant", "cratis:credential_id=grant-credential", "scope=api"),
            claims(headers, "Bearer $token")
        )
        assertEquals(ForwardedBearerKind.OAUTH, asked)
    }

    @Test
    fun `disagreeing tenant aliases, an invalid scope, an on-behalf session and an unbound grant get no identity`() {
        val session = ForwardedIdentityV2Signer.browserSession(now)
        assertNull(authenticate(session + mapOf("x-cratis-tenant-id" to "tenant-1", "x-example-tenant" to "tenant-2")))
        assertNull(authenticate(session + ("x-cratis-token-scope" to "read read")))
        assertNull(authenticate(session + ("x-cratis-credential-kind" to "oauth-grant")))
        val actor = Base64.getEncoder().encodeToString("""{"iss":"https://identity.example.test","sub":"agent"}""".toByteArray())
        assertNull(authenticate(session + mapOf("x-cratis-credential-kind" to "on-behalf-session", "x-cratis-act" to actor, "x-cratis-grant-id" to "g")))
    }

    @Test
    fun `an envelope from a hop that was not admitted is refused`() {
        val headers = ForwardedIdentityV2Signer.browserSession(now)
        val request = MockHttpServletRequest("GET", "/api/things").also { request ->
            headers.forEach(request::addHeader)
            request.addHeader(ForwardedIdentityV2Headers.SIGNATURE_HEADER, ForwardedIdentityV2Signer.envelope("GET", "/api/things", headers, now))
        }
        assertNull(authentication.authenticate(request, admitted = false))
    }
}
