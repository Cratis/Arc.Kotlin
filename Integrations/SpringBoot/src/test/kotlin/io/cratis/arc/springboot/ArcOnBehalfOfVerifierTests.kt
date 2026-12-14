// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.springboot.OnBehalfOfSigner.ACTOR
import io.cratis.arc.springboot.OnBehalfOfSigner.assertion
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class ArcOnBehalfOfVerifierTests {
    private val properties = ArcOnBehalfOfProperties().apply {
        isEnabled = true
        issuer = OnBehalfOfSigner.ISSUER
        audience = OnBehalfOfSigner.AUDIENCE
        signingKeys = listOf(ArcOnBehalfOfProperties.SigningKey().apply {
            keyId = OnBehalfOfSigner.KEY_ID
            publicKeyPem = OnBehalfOfSigner.PUBLIC_KEY_PEM
        })
    }
    private val verifier = OnBehalfOfVerifier.from(properties)

    private fun forward(
        token: String = assertion(),
        actor: String = ACTOR,
        tenant: String? = null,
        method: String = "POST",
        path: String = "/api/tasks",
        principal: String = ForwardedIdentitySigner.PRINCIPAL,
        principalId: String = "u"
    ) = OnBehalfOfForward(principal, principalId, actor, token, tenant, method, path)

    private fun failure(forward: OnBehalfOfForward, verifier: OnBehalfOfVerifier = this.verifier) = verifier.verify(forward, "u").failure

    @Test
    fun `a forward AuthProxy signed for the represented user and the actor verifies`() {
        val verification = verifier.verify(forward(), "u")

        assertNull(verification.failure)
        assertEquals("support-7", verification.assertion!!.actorSubject)
        assertEquals("u", verification.assertion.subject)
    }

    @Test
    fun `the signature, key, algorithm, issuer and audience are verified`() {
        assertEquals(OnBehalfOfFailures.INVALID_SIGNATURE, failure(forward(assertion(keyPair = OnBehalfOfSigner.otherKeys))))
        assertEquals(OnBehalfOfFailures.UNKNOWN_SIGNING_KEY, failure(forward(assertion(header = mapOf("kid" to "other")))))
        assertEquals(OnBehalfOfFailures.UNSUPPORTED_ALGORITHM, failure(forward(assertion(header = mapOf("alg" to "HS256")))))
        assertEquals(OnBehalfOfFailures.MALFORMED_ASSERTION, failure(forward(assertion(header = mapOf("crit" to listOf("exp"))))))
        assertEquals(OnBehalfOfFailures.INVALID_ISSUER, failure(forward(assertion(claims = mapOf("iss" to "https://evil.test")))))
        assertEquals(OnBehalfOfFailures.INVALID_AUDIENCE, failure(forward(assertion(claims = mapOf("aud" to "other")))))
        assertNull(failure(forward(assertion(claims = mapOf("aud" to listOf("other", OnBehalfOfSigner.AUDIENCE))))))
        assertEquals(OnBehalfOfFailures.MALFORMED_ASSERTION, failure(forward("not.a-token")))
        val tampered = assertion().split('.').let { (header, _, signature) -> "$header.${assertion(claims = mapOf("sub" to "v")).split('.')[1]}.$signature" }
        assertEquals(OnBehalfOfFailures.INVALID_SIGNATURE, failure(forward(tampered)))
    }

    @Test
    fun `the lifetime is checked and capped at five minutes`() {
        val now = 1_700_000_000L
        val clocked = OnBehalfOfVerifier(
            OnBehalfOfSigner.ISSUER,
            OnBehalfOfSigner.AUDIENCE,
            null,
            properties.clockSkew,
            mapOf(OnBehalfOfSigner.KEY_ID to OnBehalfOfSigner.keys.public as java.security.interfaces.RSAPublicKey),
            Clock.fixed(Instant.ofEpochSecond(now), ZoneOffset.UTC)
        )
        fun lifetime(issuedAt: Long?, notBefore: Long?, expires: Long?) =
            failure(forward(assertion(claims = mapOf("iat" to issuedAt, "nbf" to notBefore, "exp" to expires))), clocked)

        assertEquals(OnBehalfOfFailures.MISSING_LIFETIME, lifetime(now, now, null))
        assertEquals(OnBehalfOfFailures.MISSING_LIFETIME, lifetime(now, null, now + 60))
        assertEquals(OnBehalfOfFailures.EXPIRED, lifetime(now - 200, now - 200, now - 100))
        assertEquals(OnBehalfOfFailures.EXPIRED, lifetime(now - 200, now - 200, now - 30), "Expiry at the edge of the clock skew")
        assertEquals(OnBehalfOfFailures.NOT_YET_VALID, lifetime(now + 100, now + 100, now + 150))
        assertEquals(OnBehalfOfFailures.LIFETIME_TOO_LONG, lifetime(now, now, now + 301))
        assertNull(lifetime(now, now, now + 300), "Exactly five minutes")
        assertEquals(OnBehalfOfFailures.LIFETIME_TOO_LONG, lifetime(now - 250, now, now + 60), "Measured from the earlier of iat and nbf")
        assertNull(lifetime(now + 20, now + 20, now + 80), "Within the clock skew")
        assertNull(lifetime(now - 200, now - 200, now - 29), "Expired, but within the clock skew")
    }

    @Test
    fun `the assertion is bound to the exact identity headers, the tenant, the method and the target`() {
        assertEquals(OnBehalfOfFailures.PRINCIPAL_MISMATCH, failure(forward(principal = OnBehalfOfSigner.base64("{}"))))
        assertEquals(OnBehalfOfFailures.PRINCIPAL_MISMATCH, failure(forward(principalId = "v")))
        assertEquals(OnBehalfOfFailures.PRINCIPAL_MISMATCH, failure(forward(assertion(claims = mapOf("sub" to "v")))))
        assertEquals(OnBehalfOfFailures.ACTOR_MISMATCH, failure(forward(actor = OnBehalfOfSigner.base64("""{"userId":"support-8"}"""))))
        assertEquals(OnBehalfOfFailures.ACTOR_MISMATCH, failure(forward(assertion(claims = mapOf("act" to null)))))
        assertEquals(OnBehalfOfFailures.TENANT_MISMATCH, failure(forward(tenant = "tenant-a")))
        assertNull(failure(forward(assertion(claims = mapOf("tenant" to "tenant-a")), tenant = "tenant-a")))
        assertEquals(OnBehalfOfFailures.METHOD_MISMATCH, failure(forward(assertion(claims = mapOf("htm" to "GET")))))
        assertNull(failure(forward(assertion(claims = mapOf("htm" to "POST", "htu" to "/api/tasks")))))
        assertNull(failure(forward(assertion(claims = mapOf("htu" to "/api/a%2Fb%20c")), path = "/api/a%2fb c")))
        assertEquals(OnBehalfOfFailures.TARGET_MISMATCH, failure(forward(assertion(claims = mapOf("htu" to "/api/a/b")), path = "/api/a%2Fb")))
        assertEquals(OnBehalfOfFailures.TARGET_MISMATCH, failure(forward(assertion(claims = mapOf("htu" to "https://app.example/api/tasks")))))
    }

    @Test
    fun `the purpose, service, token identifier and header shape are checked`() {
        assertEquals(OnBehalfOfFailures.WRONG_PURPOSE, failure(forward(assertion(claims = mapOf("purpose" to "sign-in")))))
        assertEquals(OnBehalfOfFailures.MISSING_TOKEN_ID, failure(forward(assertion(claims = mapOf("jti" to null)))))
        val withService = OnBehalfOfVerifier.from(properties.apply { service = "tasks" })
        assertEquals(OnBehalfOfFailures.SERVICE_MISMATCH, failure(forward(), withService))
        assertNull(failure(forward(assertion(claims = mapOf("svc" to "tasks"))), withService))
        assertEquals(OnBehalfOfFailures.MISSING_ACTOR, failure(forward(actor = "")))
        assertEquals(OnBehalfOfFailures.REPEATED_HEADER, failure(forward(actor = "$ACTOR,$ACTOR")))
    }

    @Test
    fun `an assertion is accepted once within its lifetime`() {
        val cache = OnBehalfOfReplayCache()
        val now = Instant.ofEpochSecond(1_700_000_000)
        assertTrue(cache.tryRecord("jti-1", now.plusSeconds(60), now))
        assertFalse(cache.tryRecord("jti-1", now.plusSeconds(60), now.plusSeconds(59)))
        assertTrue(cache.tryRecord("jti-1", now.plusSeconds(200), now.plusSeconds(61)))
        val full = OnBehalfOfReplayCache(capacity = 1)
        assertTrue(full.tryRecord("a", now.plusSeconds(60), now))
        assertFalse(full.tryRecord("b", now.plusSeconds(60), now), "A full cache refuses rather than forgetting a live entry")

        val clocked = OnBehalfOfVerifier(
            OnBehalfOfSigner.ISSUER,
            OnBehalfOfSigner.AUDIENCE,
            null,
            Duration.ofSeconds(30),
            mapOf(OnBehalfOfSigner.KEY_ID to OnBehalfOfSigner.keys.public as java.security.interfaces.RSAPublicKey),
            Clock.fixed(Instant.now(), ZoneOffset.UTC)
        )
        val verified = clocked.verify(forward(), "u").assertion!!
        assertTrue(clocked.record(verified))
        assertFalse(clocked.record(verified))
    }

    @Test
    fun `an unusable configuration fails startup naming what is wrong`() {
        fun fails(configure: ArcOnBehalfOfProperties.() -> Unit, fragment: String) {
            val broken = ArcOnBehalfOfProperties().apply {
                issuer = "i"
                audience = "a"
                signingKeys = listOf(ArcOnBehalfOfProperties.SigningKey().apply { keyId = "k"; publicKeyPem = OnBehalfOfSigner.PUBLIC_KEY_PEM })
            }.apply(configure)
            val message = assertThrows(IllegalStateException::class.java) { OnBehalfOfVerifier.from(broken) }.message!!
            assertTrue(message.contains(fragment), message)
        }
        fails({ issuer = null }, "an issuer and an audience")
        fails({ signingKeys = emptyList() }, "at least one signing key")
        fails({ signingKeys[0].publicKeyPem = "-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----" }, "private key")
        fails({ signingKeys[0].publicKeyPem = "-----BEGIN PUBLIC KEY-----\nAAAA\n-----END PUBLIC KEY-----" }, "not an RSA public key")
        fails({ signingKeys = signingKeys + signingKeys }, "more than once")
        assertThrows(IllegalArgumentException::class.java) { ArcOnBehalfOfProperties().clockSkew = Duration.ofSeconds(-1) }
    }

    @Test
    fun `paths compare after percent-decoding except an encoded slash`() {
        assertEquals("/a%2Fb c", OnBehalfOfVerifier.normalizePath("/a%2fb%20c"))
        assertEquals("/ä", OnBehalfOfVerifier.normalizePath("/%C3%A4"))
        assertNull(OnBehalfOfVerifier.normalizePath("/%C3"))
    }
}
