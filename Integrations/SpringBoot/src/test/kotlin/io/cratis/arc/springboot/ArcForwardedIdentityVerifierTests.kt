// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.springboot.ForwardedIdentitySigner.BASE_HEADERS
import io.cratis.arc.springboot.ForwardedIdentitySigner.KEY
import io.cratis.arc.springboot.ForwardedIdentitySigner.NONCE_A
import io.cratis.arc.springboot.ForwardedIdentitySigner.NONCE_B
import io.cratis.arc.springboot.ForwardedIdentitySigner.PRINCIPAL
import io.cratis.arc.springboot.ForwardedIdentitySigner.TIMESTAMP
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ArcForwardedIdentityVerifierTests {
    private val verifier = verifier()

    private fun verifier(now: Long = TIMESTAMP) = ForwardedIdentityVerifier(
        "arc-test",
        mapOf("k1" to KEY),
        "x-cratis-tenant-id",
        Clock.fixed(Instant.ofEpochSecond(now), ZoneOffset.UTC),
        ForwardedIdentityReplayCache()
    )

    private fun observed(headers: Map<String, String>, signature: String): Map<String, List<String>> =
        (headers + (FORWARDED_IDENTITY_SIGNATURE_HEADER to signature)).map { (name, value) -> name.lowercase() to listOf(value) }.toMap()

    private val rehearsal = mapOf(
        REHEARSAL_HEADER to "Staging",
        AVAILABILITY_OVERRIDES_HEADER to "v1.0123456789abcdef.AQ",
        AVAILABILITY_OVERRIDE_PERMISSION_HEADER to "narrow"
    )

    @Test
    fun `the published v1 vector verifies with its exact canonical input and MAC`() {
        val canonical = ForwardedIdentitySigner.canonical("v1", "POST", "/base/a%2Fb", BASE_HEADERS)
        assertEquals(
            "Cratis.AuthProxy.ForwardedIdentity.v1\n8:arc-test\n2:k1\n10:1700000000\n43:$NONCE_A\n4:POST\n11:/base/a%2Fb\n1:3\n" +
                "21:x-ms-client-principal\n112:$PRINCIPAL\n24:x-ms-client-principal-id\n1:u\n26:x-ms-client-principal-name\n1:n\n",
            canonical
        )
        assertEquals("jgVyScoemstnZgj25AE70omcBbrUuzl9bIoesbV_BHo", ForwardedIdentitySigner.mac(canonical))
        val signature = "v1.k1.1700000000.$NONCE_A.jgVyScoemstnZgj25AE70omcBbrUuzl9bIoesbV_BHo"
        val candidate = verifier.verify("POST", "/base/a%2fb?x=1", observed(BASE_HEADERS, signature))
        assertNotNull(candidate)
        assertFalse(candidate!!.envelope.coversRehearsal)
        assertEquals("u", ForwardedClientPrincipal.read(candidate.headers)!!.id)
        assertEquals("n", ForwardedClientPrincipal.read(candidate.headers)!!.name)
    }

    @Test
    fun `the published v3 vector verifies and covers the rehearsal`() {
        val canonical = ForwardedIdentitySigner.canonical("v3", "POST", "/base/a%2Fb", BASE_HEADERS + rehearsal)
        assertEquals("sdCF7UST8_3nrcWko861IZSh0KWPNrCVyD8xTkJRD70", ForwardedIdentitySigner.mac(canonical))
        val signature = "v3.k1.1700000000.$NONCE_A.sdCF7UST8_3nrcWko861IZSh0KWPNrCVyD8xTkJRD70"
        val candidate = verifier.verify("POST", "/base/a%2fb?x=1", observed(BASE_HEADERS + rehearsal, signature))!!
        assertTrue(candidate.envelope.coversRehearsal)
        assertEquals("Staging", candidate.headers[REHEARSAL_HEADER])
        assertEquals("narrow", candidate.headers[AVAILABILITY_OVERRIDE_PERMISSION_HEADER])
    }

    @Test
    fun `the published nonce B vector verifies independently`() {
        val signature = "v1.k1.1700000000.$NONCE_B.ql7vBinbDwBTqcRq5op-eA4hyMWHf0LFh5MqPlG6qsI"
        assertNotNull(verifier.verify("POST", "/base/a%2fb?x=1", observed(BASE_HEADERS, signature)))
    }

    @Test
    fun `a rehearsal header added after signing fails a v3 proof, and a v1 proof never covers it`() {
        val v3 = "v3.k1.1700000000.$NONCE_A.sdCF7UST8_3nrcWko861IZSh0KWPNrCVyD8xTkJRD70"
        assertNull(verifier.verify("POST", "/base/a%2fb", observed(BASE_HEADERS + rehearsal + ("x-cratis-rehearsal" to "Other"), v3)))
        assertNull(verifier.verify("POST", "/base/a%2fb", observed(BASE_HEADERS, v3)))

        val v1 = "v1.k1.1700000000.$NONCE_A.jgVyScoemstnZgj25AE70omcBbrUuzl9bIoesbV_BHo"
        val candidate = verifier.verify("POST", "/base/a%2fb", observed(BASE_HEADERS + rehearsal, v1))!!
        assertNull(candidate.headers[REHEARSAL_HEADER])
    }

    @Test
    fun `header case, order and the case of path escapes do not change the MAC, and the query is not bound`() {
        val signature = "v1.k1.1700000000.$NONCE_A.jgVyScoemstnZgj25AE70omcBbrUuzl9bIoesbV_BHo"
        val reordered = linkedMapOf(
            "X-MS-CLIENT-PRINCIPAL-NAME" to listOf("n"),
            "x-ms-client-principal-id" to listOf(" u\t"),
            "x-ms-client-principal" to listOf(PRINCIPAL),
            FORWARDED_IDENTITY_SIGNATURE_HEADER to listOf(signature)
        ).mapKeys { it.key.lowercase() }
        assertNotNull(verifier.verify("POST", "/base/a%2Fb?x=2", reordered))
    }

    @Test
    fun `anything signed that changes, or anything not exactly one envelope, is rejected`() {
        val signature = "v1.k1.1700000000.$NONCE_A.jgVyScoemstnZgj25AE70omcBbrUuzl9bIoesbV_BHo"
        assertNull(verifier.verify("PUT", "/base/a%2fb", observed(BASE_HEADERS, signature)))
        assertNull(verifier.verify("POST", "/base/a/b", observed(BASE_HEADERS, signature)))
        assertNull(verifier.verify("POST", "/base/a%252Fb", observed(BASE_HEADERS, signature)))
        assertNull(verifier.verify("post", "/base/a%2fb", observed(BASE_HEADERS, signature)))
        assertNull(verifier.verify("POST", "/base/a%2fb", observed(BASE_HEADERS + ("x-ms-client-principal-name" to "m"), signature)))
        assertNull(verifier.verify("POST", "/base/a%2fb", observed(BASE_HEADERS + ("x-cratis-tenant-id" to "acme"), signature)))
        assertNull(verifier.verify("POST", "/base/a%2fb", observed(BASE_HEADERS, signature.replace("v1.", "v2."))))
        assertNull(verifier.verify("POST", "/base/a%2fb", observed(BASE_HEADERS, signature.replace("k1", "k2"))))
        assertNull(verifier.verify("POST", "/base/a%2fb", observed(BASE_HEADERS, "$signature=")))
        assertNull(verifier.verify("POST", "/base/a%2fb", observed(BASE_HEADERS, "$signature.extra")))
        val twice = observed(BASE_HEADERS, signature) + ("x-ms-client-principal-id" to listOf("u", "u"))
        assertNull(verifier.verify("POST", "/base/a%2fb", twice))
        val otherAudience = ForwardedIdentityVerifier("other", mapOf("k1" to KEY), null, Clock.fixed(Instant.ofEpochSecond(TIMESTAMP), ZoneOffset.UTC))
        assertNull(otherAudience.verify("POST", "/base/a%2fb", observed(BASE_HEADERS, signature)))
    }

    @Test
    fun `the freshness window is 60 seconds back and 30 ahead, inclusive`() {
        fun signed(timestamp: Long) = observed(BASE_HEADERS, ForwardedIdentitySigner.envelope("v1", "GET", "/", BASE_HEADERS, timestamp))
        assertNotNull(verifier.verify("GET", "/", signed(1699999940)))
        assertNotNull(verifier.verify("GET", "/", signed(1700000030)))
        assertNull(verifier.verify("GET", "/", signed(1699999939)))
        assertNull(verifier.verify("GET", "/", signed(1700000031)))
    }

    @Test
    fun `a nonce is accepted once, and an invalid MAC does not poison it`() {
        val valid = "v1.k1.1700000000.$NONCE_A.jgVyScoemstnZgj25AE70omcBbrUuzl9bIoesbV_BHo"
        val invalid = "v1.k1.1700000000.$NONCE_A.AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
        assertNull(verifier.verify("POST", "/base/a%2fb", observed(BASE_HEADERS, invalid)))
        val first = verifier.verify("POST", "/base/a%2fb", observed(BASE_HEADERS, valid))!!
        assertTrue(verifier.reserve(first))
        val again = verifier.verify("POST", "/base/a%2fb", observed(BASE_HEADERS, valid))!!
        assertFalse(verifier.reserve(again))
    }

    @Test
    fun `a principal whose identifier does not match the signed id is not established`() {
        val headers = BASE_HEADERS + ("x-ms-client-principal-id" to "someone-else")
        val signed = verifier.verify("GET", "/", observed(headers, ForwardedIdentitySigner.envelope("v1", "GET", "/", headers)))!!
        assertNull(ForwardedClientPrincipal.read(signed.headers))
        val encoded = BASE_HEADERS + ("x-ms-client-principal-id" to "UTF-8''u")
        val decoded = verifier.verify("GET", "/", observed(encoded, ForwardedIdentitySigner.envelope("v1", "GET", "/", encoded)))!!
        val principal = ForwardedClientPrincipal.read(decoded.headers)!!
        assertEquals("u", principal.id)
        assertTrue(principal.isAuthenticated)
        assertEquals("aad", principal.claims.single { it.type == "urn:cratis:arc:identity:provider" }.value)
    }

    @Test
    fun `an invalid configuration fails with a message naming what is wrong and never the secret`() {
        fun configured(audience: String?, vararg keys: Pair<String?, String?>) = ArcForwardedIdentityProperties().also { properties ->
            properties.audience = audience
            properties.keys = keys.map { (id, secret) -> ArcForwardedIdentityProperties.Key().also { it.keyId = id; it.secretBase64 = secret } }
        }
        val secret = ForwardedIdentitySigner.KEY_BASE64
        assertNotNull(forwardedIdentityVerifier(configured("arc-test", "k1" to secret), null))
        assertTrue(assertThrows<IllegalStateException> { forwardedIdentityVerifier(configured(" ", "k1" to secret), null) }.message!!.contains("audience"))
        assertTrue(assertThrows<IllegalStateException> { forwardedIdentityVerifier(configured("arc-test"), null) }.message!!.contains("1 to 8"))
        assertTrue(assertThrows<IllegalStateException> { forwardedIdentityVerifier(configured("arc-test", "k 1" to secret), null) }.message!!.contains("key-id"))
        val short = assertThrows<IllegalStateException> { forwardedIdentityVerifier(configured("arc-test", "k1" to "c2hvcnQ="), null) }
        assertTrue(short.message!!.contains("secret-base64"))
        assertFalse(short.message!!.contains("c2hvcnQ="))
        assertTrue(
            assertThrows<IllegalStateException> { forwardedIdentityVerifier(configured("arc-test", "k1" to secret, "k1" to secret), null) }
                .message!!.contains("more than once")
        )
    }
}
