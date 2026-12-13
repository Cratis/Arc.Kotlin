// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import java.security.KeyFactory
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/**
 * Signs signed forwarded identity v2 envelopes in tests with the TEST-ONLY `k1` key of the published vectors, the way a
 * producer does: canonical bytes, ES256 in the fixed-width `r || s` form, a fresh 16-byte nonce.
 */
internal object ForwardedIdentityV2Signer {
    const val AUDIENCE = "example-api"
    const val REALM_ISSUER = "https://identity.example.test"
    const val SUBJECT = "8b167ad2-0f89-4c78-9d42-6d4580495d32"
    const val KEY_ID = "k1"

    private val fixture: JsonNode = JsonMapper.builder().build().readTree(
        ForwardedIdentityV2Signer::class.java.getResourceAsStream("/forwarded-identity-v2/forwarded-identity-v2-vectors.json")
    )
    private val signer: JsonNode = fixture.get("testKeys").first { it.get("name").stringValue() == "signer" }

    /** The public key PEM of the signing key. */
    val publicKeyPem: String = signer.get("publicKeyPem").stringValue()

    private val principal = Base64.getEncoder().encodeToString(
        """{"identityProvider":"https://login.example.test","userId":"$SUBJECT","userDetails":"Test User","userRoles":["user"],"claims":[]}"""
            .toByteArray()
    )

    /** The covered headers of a direct browser session of the test person. */
    fun browserSession(now: Long): Map<String, String> = linkedMapOf(
        "x-ms-client-principal" to principal,
        "x-ms-client-principal-id" to SUBJECT,
        "x-ms-client-principal-name" to "Test User",
        "x-cratis-credential-kind" to "browser-session",
        "x-cratis-credential-id" to "credential-test",
        "x-cratis-issuer" to REALM_ISSUER,
        "x-cratis-subject" to SUBJECT,
        "x-cratis-idp" to "https://login.example.test",
        "x-cratis-auth-time" to (now - 100).toString(),
        "x-cratis-acr" to "basic",
        "x-cratis-sender-binding" to "none",
        "x-cratis-token-scope" to "example:read example:write"
    )

    /** The `v2.<kid>.<ts>.<nonce>.<sig>` envelope over [headers] for [method] and [rawTarget], signed at [timestamp]. */
    fun envelope(method: String, rawTarget: String, headers: Map<String, String>, timestamp: Long, tenantHeader: String? = null): String {
        val nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(16).also(SecureRandom()::nextBytes))
        val parts = listOf("v2", KEY_ID, timestamp.toString(), nonce, "")
        val request = ForwardedIdentityV2Request(method, rawTarget, headers.map { ForwardedIdentityV2Header(it.key, it.value) }, true, true)
        val settings = ForwardedIdentityV2Settings(AUDIENCE, REALM_ISSUER, tenantHeader, emptyMap())
        val bytes = ForwardedIdentityV2Canonicalization.create(settings, request, parts).bytes
        val key = KeyFactory.getInstance("EC").generatePrivate(
            PKCS8EncodedKeySpec(Base64.getMimeDecoder().decode(signer.get("privateKeyPem").stringValue().lines().filterNot { it.startsWith("-----") }.joinToString("")))
        )
        val signature = Signature.getInstance("SHA256withECDSAinP1363Format").run {
            initSign(key)
            update(bytes)
            sign()
        }
        return "v2.$KEY_ID.$timestamp.$nonce.${Base64.getUrlEncoder().withoutPadding().encodeToString(signature)}"
    }
}
