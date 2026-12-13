// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import java.nio.charset.StandardCharsets
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Signs requests the way AuthProxy does, written from the published wire contract and independent of the verifier, so the
 * tests compare two implementations of it.
 */
internal object ForwardedIdentitySigner {
    /** The public test-only key of the published vectors: the bytes 0x00 to 0x1f. */
    val KEY: ByteArray = ByteArray(32) { it.toByte() }
    val KEY_BASE64: String = Base64.getEncoder().encodeToString(KEY)
    const val AUDIENCE = "arc-test"
    const val KEY_ID = "k1"
    const val TIMESTAMP = 1700000000L
    const val NONCE_A = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
    const val NONCE_B = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE"
    const val PRINCIPAL = "eyJpZGVudGl0eVByb3ZpZGVyIjoiYWFkIiwidXNlcklkIjoidSIsInVzZXJEZXRhaWxzIjoibiIsInVzZXJSb2xlcyI6W10sImNsYWltcyI6W119"

    /** The headers of the published base request: the principal of `u`, named `n`. */
    val BASE_HEADERS: Map<String, String> = mapOf(
        "x-ms-client-principal" to PRINCIPAL,
        "x-ms-client-principal-id" to "u",
        "x-ms-client-principal-name" to "n"
    )

    private fun frame(value: String) = "${value.toByteArray(StandardCharsets.UTF_8).size}:$value\n"

    /** The canonical input of a request signed with [version] over the escaped [path] and the covered [headers]. */
    fun canonical(
        version: String,
        method: String,
        path: String,
        headers: Map<String, String>,
        timestamp: Long = TIMESTAMP,
        nonce: String = NONCE_A,
        audience: String = AUDIENCE
    ): String {
        val covered = headers.mapKeys { it.key.lowercase() }.toSortedMap()
        val builder = StringBuilder("Cratis.AuthProxy.ForwardedIdentity.$version\n")
        listOf(audience, KEY_ID, timestamp.toString(), nonce, method, path, covered.size.toString()).forEach { builder.append(frame(it)) }
        covered.forEach { (name, value) -> builder.append(frame(name)).append(frame(value)) }
        return builder.toString()
    }

    /** The unpadded base64url HMAC-SHA256 of [canonical]. */
    fun mac(canonical: String, key: ByteArray = KEY): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(canonical.toByteArray(StandardCharsets.UTF_8))
        )

    /** The envelope of a request signed with [version]. */
    fun envelope(
        version: String,
        method: String,
        path: String,
        headers: Map<String, String>,
        timestamp: Long = TIMESTAMP,
        nonce: String = NONCE_A,
        audience: String = AUDIENCE
    ): String = "$version.$KEY_ID.$timestamp.$nonce.${mac(canonical(version, method, path, headers, timestamp, nonce, audience))}"

    /** A fresh nonce: 32 random bytes, unpadded base64url. */
    fun nonce(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { java.security.SecureRandom().nextBytes(it) })
}
