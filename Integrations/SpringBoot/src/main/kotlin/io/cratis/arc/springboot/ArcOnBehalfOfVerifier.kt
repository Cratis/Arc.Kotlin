// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.X509EncodedKeySpec
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

internal const val ON_BEHALF_ACTOR_HEADER = "x-cratis-on-behalf-actor"
internal const val ON_BEHALF_ASSERTION_HEADER = "x-cratis-on-behalf-assertion"

/** The values of a request an on-behalf forward is verified against, exactly as they were received. */
internal class OnBehalfOfForward(
    val principal: String,
    val principalId: String,
    val actor: String?,
    val assertion: String?,
    val tenant: String?,
    val method: String,
    /** The percent-encoded absolute path the application received, context path included, without the query. */
    val path: String
)

/** The verified claims of an on-behalf assertion. */
internal class OnBehalfOfAssertion(
    val subject: String,
    val actorSubject: String,
    val tenant: String?,
    val principalHash: String,
    val actorHash: String,
    val method: String?,
    val target: String?,
    val tokenId: String,
    val expires: Instant
)

/** Why an on-behalf forward fails authentication; the reasons Arc on .NET logs. */
internal object OnBehalfOfFailures {
    const val NOT_ENABLED = "on-behalf forwarding is not enabled on this host"
    const val REPEATED_HEADER = "an on-behalf header was repeated"
    const val MISSING_ACTOR = "on-behalf forward has an empty actor"
    const val INVALID_ACTOR = "invalid representation of the on-behalf actor"
    const val ACTOR_IS_REPRESENTED_USER = "an identity cannot act on behalf of itself"
    const val MISSING_ASSERTION = "on-behalf forward carries no assertion"
    const val MALFORMED_ASSERTION = "the on-behalf assertion is malformed"
    const val UNSUPPORTED_ALGORITHM = "the on-behalf assertion is not signed with RS256"
    const val UNKNOWN_SIGNING_KEY = "the on-behalf assertion is signed with an unknown key"
    const val INVALID_SIGNATURE = "the on-behalf assertion signature is invalid"
    const val INVALID_ISSUER = "the on-behalf assertion has the wrong issuer"
    const val INVALID_AUDIENCE = "the on-behalf assertion has the wrong audience"
    const val MISSING_LIFETIME = "the on-behalf assertion has no nbf or exp"
    const val NOT_YET_VALID = "the on-behalf assertion is not yet valid"
    const val EXPIRED = "the on-behalf assertion has expired"
    const val LIFETIME_TOO_LONG = "the on-behalf assertion lives longer than five minutes"
    const val SERVICE_MISMATCH = "the on-behalf assertion is for another service"
    const val WRONG_PURPOSE = "the on-behalf assertion is not for a forwarded request"
    const val MISSING_TOKEN_ID = "the on-behalf assertion has no jti"
    const val PRINCIPAL_MISMATCH = "the on-behalf assertion does not match the represented user's headers"
    const val ACTOR_MISMATCH = "the on-behalf assertion does not match the actor header"
    const val TENANT_MISMATCH = "the on-behalf assertion is for another tenant"
    const val METHOD_MISMATCH = "the on-behalf assertion is for another HTTP method"
    const val TARGET_MISMATCH = "the on-behalf assertion is for another target"
    const val REPLAYED = "the on-behalf assertion has already been used"
}

/** The outcome of verifying an on-behalf forward: the verified assertion, or why it was refused. */
internal class OnBehalfOfVerification private constructor(val assertion: OnBehalfOfAssertion?, val failure: String?) {
    companion object {
        fun verified(assertion: OnBehalfOfAssertion) = OnBehalfOfVerification(assertion, null)

        fun failed(reason: String) = OnBehalfOfVerification(null, reason)
    }
}

/**
 * Verifies the on-behalf forwards of Cratis AuthProxy exactly as Arc on .NET does: a compact RS256 JWS whose `kid` names a
 * configured public key, issued by the configured issuer for the configured audience (and service, when set), for the
 * purpose `on-behalf-forward`, living at most five minutes, bound by `principal_hash`, `sub`, `actor_hash` and `act.sub`
 * to the exact identity headers it travels with, to the tenant header when the request has one, and to `htm` and `htu`
 * when it carries them. A `jti` is accepted once per process within its lifetime.
 */
internal class OnBehalfOfVerifier(
    private val issuer: String,
    private val audience: String,
    private val service: String?,
    private val clockSkew: Duration,
    private val keys: Map<String, RSAPublicKey>,
    private val clock: Clock = Clock.systemUTC(),
    private val replays: OnBehalfOfReplayCache = OnBehalfOfReplayCache()
) {
    /** Verifies [forward] for the represented user [representedUserId]; records nothing. */
    fun verify(forward: OnBehalfOfForward, representedUserId: String): OnBehalfOfVerification {
        if (isRepeated(forward.actor) || isRepeated(forward.assertion)) return OnBehalfOfVerification.failed(OnBehalfOfFailures.REPEATED_HEADER)
        if (forward.actor.isNullOrBlank()) return OnBehalfOfVerification.failed(OnBehalfOfFailures.MISSING_ACTOR)
        if (forward.assertion.isNullOrBlank()) return OnBehalfOfVerification.failed(OnBehalfOfFailures.MISSING_ASSERTION)
        val now = clock.instant()
        val parsed = parse(forward.assertion, now)
        val assertion = parsed.assertion ?: return parsed
        return check(assertion, forward, representedUserId)?.let(OnBehalfOfVerification::failed) ?: parsed
    }

    /** Records the `jti` of a verified [assertion]; false when it was accepted before within its lifetime. */
    fun record(assertion: OnBehalfOfAssertion): Boolean = replays.tryRecord(assertion.tokenId, assertion.expires + clockSkew, clock.instant())

    private fun parse(token: String, now: Instant): OnBehalfOfVerification {
        val parts = token.split('.')
        if (parts.size != 3) return OnBehalfOfVerification.failed(OnBehalfOfFailures.MALFORMED_ASSERTION)
        val headerBytes = base64Url(parts[0])
        val payloadBytes = base64Url(parts[1])
        val signature = base64Url(parts[2])
        if (headerBytes == null || payloadBytes == null || signature == null) {
            return OnBehalfOfVerification.failed(OnBehalfOfFailures.MALFORMED_ASSERTION)
        }
        val header = json(headerBytes)
        val payload = json(payloadBytes)
        if (header == null || payload == null) return OnBehalfOfVerification.failed(OnBehalfOfFailures.MALFORMED_ASSERTION)
        verifySignature(header, parts, signature)?.let { return OnBehalfOfVerification.failed(it) }
        return verifyClaims(payload, now)
    }

    private fun verifySignature(header: JsonNode, parts: List<String>, signature: ByteArray): String? {
        if (header.has("crit")) return OnBehalfOfFailures.MALFORMED_ASSERTION
        if (string(header, "alg") != "RS256") return OnBehalfOfFailures.UNSUPPORTED_ALGORITHM
        val key = string(header, "kid")?.let(keys::get) ?: return OnBehalfOfFailures.UNKNOWN_SIGNING_KEY
        val verifier = Signature.getInstance("SHA256withRSA")
        verifier.initVerify(key)
        verifier.update("${parts[0]}.${parts[1]}".toByteArray(StandardCharsets.US_ASCII))
        val valid = try {
            verifier.verify(signature)
        } catch (_: java.security.SignatureException) {
            false
        }
        return if (valid) null else OnBehalfOfFailures.INVALID_SIGNATURE
    }

    @Suppress("ReturnCount", "CyclomaticComplexMethod")
    private fun verifyClaims(payload: JsonNode, now: Instant): OnBehalfOfVerification {
        if (string(payload, "iss") != issuer) return OnBehalfOfVerification.failed(OnBehalfOfFailures.INVALID_ISSUER)
        if (!hasAudience(payload)) return OnBehalfOfVerification.failed(OnBehalfOfFailures.INVALID_AUDIENCE)
        val notBefore = time(payload, "nbf")
        val expires = time(payload, "exp")
        if (notBefore == null || expires == null) return OnBehalfOfVerification.failed(OnBehalfOfFailures.MISSING_LIFETIME)
        val issuedAt = time(payload, "iat") ?: notBefore
        val start = if (issuedAt.isBefore(notBefore)) issuedAt else notBefore
        if (Duration.between(start, expires) > MAXIMUM_LIFETIME) return OnBehalfOfVerification.failed(OnBehalfOfFailures.LIFETIME_TOO_LONG)
        if (now.plus(clockSkew).isBefore(notBefore)) return OnBehalfOfVerification.failed(OnBehalfOfFailures.NOT_YET_VALID)
        if (!now.minus(clockSkew).isBefore(expires)) return OnBehalfOfVerification.failed(OnBehalfOfFailures.EXPIRED)
        if (string(payload, "purpose") != FORWARD_PURPOSE) return OnBehalfOfVerification.failed(OnBehalfOfFailures.WRONG_PURPOSE)
        if (!service.isNullOrEmpty() && string(payload, "svc") != service) {
            return OnBehalfOfVerification.failed(OnBehalfOfFailures.SERVICE_MISMATCH)
        }
        val tokenId = string(payload, "jti")
        if (tokenId.isNullOrEmpty()) return OnBehalfOfVerification.failed(OnBehalfOfFailures.MISSING_TOKEN_ID)
        val subject = string(payload, "sub")
        val principalHash = string(payload, "principal_hash")
        if (subject.isNullOrEmpty() || principalHash.isNullOrEmpty()) return OnBehalfOfVerification.failed(OnBehalfOfFailures.PRINCIPAL_MISMATCH)
        val actorSubject = payload.get("act")?.takeIf(JsonNode::isObject)?.let { string(it, "sub") }
        val actorHash = string(payload, "actor_hash")
        if (actorSubject.isNullOrEmpty() || actorHash.isNullOrEmpty()) return OnBehalfOfVerification.failed(OnBehalfOfFailures.ACTOR_MISMATCH)
        return OnBehalfOfVerification.verified(
            OnBehalfOfAssertion(
                subject,
                actorSubject,
                string(payload, "tenant"),
                principalHash,
                actorHash,
                string(payload, "htm"),
                string(payload, "htu"),
                tokenId,
                expires
            )
        )
    }

    private fun check(assertion: OnBehalfOfAssertion, forward: OnBehalfOfForward, representedUserId: String): String? {
        if (!hashMatches(assertion.principalHash, forward.principal) ||
            assertion.subject != representedUserId ||
            ForwardedIdentityVerifier.decodeHeaderValue(forward.principalId) != representedUserId
        ) {
            return OnBehalfOfFailures.PRINCIPAL_MISMATCH
        }
        if (!hashMatches(assertion.actorHash, forward.actor.orEmpty())) return OnBehalfOfFailures.ACTOR_MISMATCH
        if (!forward.tenant.isNullOrEmpty() && assertion.tenant != forward.tenant) return OnBehalfOfFailures.TENANT_MISMATCH
        if (assertion.method != null && assertion.method != forward.method) return OnBehalfOfFailures.METHOD_MISMATCH
        val target = assertion.target ?: return null
        val signed = if (target.startsWith('/')) normalizePath(target) else null
        val received = normalizePath(forward.path)
        return if (signed != null && signed == received) null else OnBehalfOfFailures.TARGET_MISMATCH
    }

    private fun hasAudience(payload: JsonNode): Boolean {
        val value = payload.get("aud") ?: return false
        return when {
            value.isString -> value.stringValue() == audience
            value.isArray -> value.any { it.isString && it.stringValue() == audience }
            else -> false
        }
    }

    companion object {
        /** The purpose an assertion for a forwarded request carries. */
        const val FORWARD_PURPOSE = "on-behalf-forward"

        /** The longest lifetime an assertion may have. */
        val MAXIMUM_LIFETIME: Duration = Duration.ofMinutes(5)

        private val mapper = JsonMapper.builder().build()
        private val base64UrlAlphabet = Regex("^[A-Za-z0-9_-]+$")

        /** The unpadded base64url SHA-256 of the ASCII bytes of [headerValue]. */
        fun sha256Of(headerValue: String): String = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(headerValue.toByteArray(StandardCharsets.US_ASCII)))

        /**
         * Normalizes a percent-encoded path the way ASP.NET Core decodes a request path: every escape is decoded except
         * `%2F`, which stays encoded so `/a%2Fb` and `/a/b` remain different paths. `null` when it is not valid UTF-8.
         */
        fun normalizePath(path: String): String? {
            val octets = ByteArrayOutputStream(path.length)
            var index = 0
            while (index < path.length) {
                val character = path[index]
                if (character == '%' && index + 2 < path.length && isHex(path[index + 1]) && isHex(path[index + 2])) {
                    val octet = path.substring(index + 1, index + 3).toInt(16)
                    if (octet == '/'.code) octets.write("%2F".toByteArray(StandardCharsets.US_ASCII)) else octets.write(octet)
                    index += 3
                } else {
                    val length = if (Character.isHighSurrogate(character) && index + 1 < path.length) 2 else 1
                    octets.write(path.substring(index, index + length).toByteArray(StandardCharsets.UTF_8))
                    index += length
                }
            }
            return try {
                StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(octets.toByteArray()))
                    .toString()
            } catch (_: java.nio.charset.CharacterCodingException) {
                null
            }
        }

        /**
         * The verifier [properties] configure. Throws [IllegalStateException] naming what makes the configuration
         * unusable: no issuer, audience or keys, a blank or duplicate key identifier, or a key that is not an RSA public
         * key of at least 2048 bits, including a private key.
         */
        fun from(properties: ArcOnBehalfOfProperties): OnBehalfOfVerifier {
            val issuer = properties.issuer?.takeIf(String::isNotBlank)
            val audience = properties.audience?.takeIf(String::isNotBlank)
            check(issuer != null && audience != null) { problem("an issuer and an audience are required") }
            check(properties.signingKeys.isNotEmpty()) { problem("at least one signing key is required") }
            val keys = LinkedHashMap<String, RSAPublicKey>()
            for (key in properties.signingKeys) {
                val keyId = key.keyId?.takeIf(String::isNotBlank) ?: error(problem("every signing key needs a key identifier"))
                val pem = key.publicKeyPem?.takeIf(String::isNotBlank) ?: error(problem("the signing key '$keyId' has no public key"))
                check(!pem.contains("PRIVATE KEY", ignoreCase = true)) {
                    problem("the signing key '$keyId' is a private key - configure the public key only")
                }
                val publicKey = readPublicKey(pem) ?: error(problem("the signing key '$keyId' is not an RSA public key in PEM form"))
                check(publicKey.modulus.bitLength() >= MINIMUM_KEY_SIZE) {
                    problem("the signing key '$keyId' is shorter than $MINIMUM_KEY_SIZE bits")
                }
                check(keys.put(keyId, publicKey) == null) { problem("the key identifier '$keyId' is configured more than once") }
            }
            return OnBehalfOfVerifier(issuer, audience, properties.service, properties.clockSkew, keys)
        }

        private const val MINIMUM_KEY_SIZE = 2048

        private fun problem(reason: String) = "cratis.arc.on-behalf-of is enabled but misconfigured: $reason."

        private fun readPublicKey(pem: String): RSAPublicKey? {
            val pkcs1 = pem.contains("BEGIN RSA PUBLIC KEY")
            val body = pem.lineSequence().filterNot { it.startsWith("-----") }.joinToString("").filterNot(Char::isWhitespace)
            return try {
                val der = Base64.getDecoder().decode(body)
                val spki = if (pkcs1) subjectPublicKeyInfoOf(der) else der
                KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(spki)) as? RSAPublicKey
            } catch (_: Exception) {
                null
            }
        }

        // Wraps a PKCS#1 RSAPublicKey in a SubjectPublicKeyInfo with the rsaEncryption algorithm identifier.
        private fun subjectPublicKeyInfoOf(pkcs1: ByteArray): ByteArray {
            val algorithm = byteArrayOf(0x30, 0x0d, 0x06, 0x09, 0x2a, 0x86.toByte(), 0x48, 0x86.toByte(), 0xf7.toByte(), 0x0d, 0x01, 0x01, 0x01, 0x05, 0x00)
            val bitString = byteArrayOf(0x03) + length(pkcs1.size + 1) + byteArrayOf(0x00) + pkcs1
            val content = algorithm + bitString
            return byteArrayOf(0x30) + length(content.size) + content
        }

        private fun length(size: Int): ByteArray = when {
            size < 0x80 -> byteArrayOf(size.toByte())
            size < 0x100 -> byteArrayOf(0x81.toByte(), size.toByte())
            else -> byteArrayOf(0x82.toByte(), (size shr 8).toByte(), size.toByte())
        }

        private fun hashMatches(expected: String, headerValue: String): Boolean = MessageDigest.isEqual(
            expected.toByteArray(StandardCharsets.US_ASCII),
            sha256Of(headerValue).toByteArray(StandardCharsets.US_ASCII)
        )

        // A repeated header arrives joined by a comma, which neither base64 nor a compact JWS contains.
        private fun isRepeated(value: String?): Boolean = value?.contains(',') == true

        private fun isHex(character: Char) = character in '0'..'9' || character in 'a'..'f' || character in 'A'..'F'

        private fun base64Url(value: String): ByteArray? {
            if (value.isEmpty() || value.length % 4 == 1 || !base64UrlAlphabet.matches(value)) return null
            return try {
                Base64.getUrlDecoder().decode(value)
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        private fun json(bytes: ByteArray): JsonNode? = try {
            mapper.readTree(bytes)?.takeIf(JsonNode::isObject)
        } catch (_: Exception) {
            null
        }

        private fun string(node: JsonNode, name: String): String? = node.get(name)?.takeIf(JsonNode::isString)?.stringValue()

        private fun time(node: JsonNode, name: String): Instant? {
            val value = node.get(name)?.takeIf(JsonNode::isNumber) ?: return null
            val seconds = value.asDouble()
            if (seconds < 0 || seconds > Instant.MAX.epochSecond) return null
            return Instant.ofEpochSecond(kotlin.math.floor(seconds).toLong())
        }
    }
}

/**
 * Remembers the `jti` of every accepted on-behalf assertion until it expires, so an assertion is accepted once per
 * process. With several instances, an assertion replayed to another instance within its lifetime is not detected; the
 * five-minute ceiling bounds that window. Holds at most [capacity] live entries and refuses more rather than forgetting
 * a live one.
 */
internal class OnBehalfOfReplayCache(private val capacity: Int = 100_000) {
    private val seen = ConcurrentHashMap<String, Instant>()
    private val recorded = AtomicInteger()

    fun tryRecord(tokenId: String, keepUntil: Instant, now: Instant): Boolean {
        if (recorded.incrementAndGet() % PURGE_EVERY == 0 || seen.size >= capacity) purge(now)
        if (seen.size >= capacity) return false
        var accepted = false
        seen.compute(tokenId) { _, until ->
            if (until != null && until.isAfter(now)) {
                until
            } else {
                accepted = true
                keepUntil
            }
        }
        return accepted
    }

    private fun purge(now: Instant) {
        seen.entries.removeIf { !it.value.isAfter(now) }
    }

    private companion object {
        const val PURGE_EVERY = 1024
    }
}
