// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64
import java.util.UUID

/**
 * Issues on-behalf forwards the way AuthProxy does, written from the published contract in Arc's acting-on-behalf-of
 * documentation and independent of the verifier: an actor client principal and an RS256 compact JWS binding it to the
 * represented user. Test-only keys, generated per run.
 */
internal object OnBehalfOfSigner {
    const val ISSUER = "https://authproxy.example.test"
    const val AUDIENCE = "arc-on-behalf"
    const val KEY_ID = "on-behalf-1"

    val keys: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    val otherKeys: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    /** The public key in PEM form, as an application configures it. */
    val PUBLIC_KEY_PEM: String = pem("PUBLIC KEY", keys.public.encoded)

    /** The actor principal of a support person `support-7`, named `Sam Support`, with a role that must never authorize. */
    val ACTOR: String = base64(
        """{"identityProvider":"aad","userId":"support-7","userDetails":"Sam Support","userRoles":["Admin"],"claims":[]}"""
    )

    /** The on-behalf headers for the published base principal `u`, acted on by [actor]. */
    fun headers(actor: String = ACTOR, claims: Map<String, Any?> = emptyMap(), keyPair: KeyPair = keys, header: Map<String, Any?> = emptyMap()) =
        ForwardedIdentitySigner.BASE_HEADERS + mapOf(
            ON_BEHALF_ACTOR_HEADER to actor,
            ON_BEHALF_ASSERTION_HEADER to assertion(actor, claims, keyPair, header)
        )

    /** An assertion binding [actor] to the published base principal; [claims] override or, with null, remove claims. */
    fun assertion(actor: String = ACTOR, claims: Map<String, Any?> = emptyMap(), keyPair: KeyPair = keys, header: Map<String, Any?> = emptyMap()): String {
        val now = System.currentTimeMillis() / 1000
        val defaults = linkedMapOf<String, Any?>(
            "iss" to ISSUER,
            "aud" to AUDIENCE,
            "sub" to "u",
            "act" to mapOf("sub" to "support-7"),
            "principal_hash" to sha256(ForwardedIdentitySigner.PRINCIPAL),
            "actor_hash" to sha256(actor),
            "purpose" to "on-behalf-forward",
            "jti" to UUID.randomUUID().toString(),
            "iat" to now,
            "nbf" to now,
            "exp" to now + 60
        )
        claims.forEach { (name, value) -> if (value == null) defaults.remove(name) else defaults[name] = value }
        val joseHeader = linkedMapOf<String, Any?>("alg" to "RS256", "kid" to KEY_ID, "typ" to "JWT")
        header.forEach { (name, value) -> if (value == null) joseHeader.remove(name) else joseHeader[name] = value }
        val signingInput = "${base64Url(json(joseHeader))}.${base64Url(json(defaults))}"
        val signature = Signature.getInstance("SHA256withRSA").apply {
            initSign(keyPair.private)
            update(signingInput.toByteArray(StandardCharsets.US_ASCII))
        }.sign()
        return "$signingInput.${Base64.getUrlEncoder().withoutPadding().encodeToString(signature)}"
    }

    /** The unpadded base64url SHA-256 of the ASCII bytes of [value]. */
    fun sha256(value: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.US_ASCII)))

    fun base64(value: String): String = Base64.getEncoder().encodeToString(value.toByteArray(StandardCharsets.UTF_8))

    private fun base64Url(value: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(StandardCharsets.UTF_8))

    private fun pem(type: String, der: ByteArray) =
        "-----BEGIN $type-----\n${Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der)}\n-----END $type-----\n"

    private fun json(value: Any?): String = when (value) {
        null -> "null"
        is String -> "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        is Number, is Boolean -> value.toString()
        is Map<*, *> -> value.entries.joinToString(",", "{", "}") { (name, item) -> "${json(name.toString())}:${json(item)}" }
        is List<*> -> value.joinToString(",", "[", "]") { json(it) }
        else -> json(value.toString())
    }
}
