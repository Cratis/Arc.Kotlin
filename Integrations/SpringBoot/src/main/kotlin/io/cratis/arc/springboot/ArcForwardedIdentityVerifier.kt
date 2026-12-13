// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Clock
import java.util.Base64
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal const val FORWARDED_IDENTITY_SIGNATURE_HEADER = "x-cratis-forwarded-identity-signature"
internal const val CLIENT_PRINCIPAL_HEADER = "x-ms-client-principal"
internal const val CLIENT_PRINCIPAL_ID_HEADER = "x-ms-client-principal-id"
internal const val CLIENT_PRINCIPAL_NAME_HEADER = "x-ms-client-principal-name"
internal const val ON_BEHALF_HEADER_PREFIX = "x-cratis-on-behalf"
internal const val REHEARSAL_HEADER = "x-cratis-rehearsal"
internal const val AVAILABILITY_OVERRIDES_HEADER = "x-cratis-availability-overrides"
internal const val AVAILABILITY_OVERRIDE_PERMISSION_HEADER = "x-cratis-availability-override-permission"

/** A parsed `v1.<kid>.<ts>.<nonce>.<mac>` (or `v3`) forwarded-identity envelope. */
internal class ForwardedIdentityEnvelope(
    val version: String,
    val keyId: String,
    val timestampText: String,
    val timestamp: Long,
    val nonce: String,
    val mac: ByteArray
) {
    /** Whether the proof covers the rehearsal, the availability overrides and the override permission. */
    val coversRehearsal: Boolean get() = version == V3

    companion object {
        const val V1 = "v1"
        const val V3 = "v3"
        private val keyIdPattern = Regex("^[A-Za-z0-9_-]{1,64}$")
        private val timestampPattern = Regex("^(0|[1-9][0-9]{0,18})$")
        private val base64UrlPattern = Regex("^[A-Za-z0-9_-]{43}$")

        fun isKeyId(value: String): Boolean = keyIdPattern.matches(value)

        /** The envelope [value] holds, or `null` when it is not exactly a valid envelope. */
        fun parse(value: String): ForwardedIdentityEnvelope? {
            if (value.isEmpty() || value.length > 256 || value.any { it.code > 127 }) return null
            val parts = value.split('.')
            if (parts.size != 5) return null
            val (version, keyId, timestampText, nonce, macText) = parts
            if ((version != V1 && version != V3) || !isKeyId(keyId) || !timestampPattern.matches(timestampText)) return null
            val timestamp = timestampText.toLongOrNull() ?: return null
            if (decode32(nonce) == null) return null
            val mac = decode32(macText) ?: return null
            return ForwardedIdentityEnvelope(version, keyId, timestampText, timestamp, nonce, mac)
        }

        private fun decode32(text: String): ByteArray? {
            if (!base64UrlPattern.matches(text)) return null
            val bytes = try {
                Base64.getUrlDecoder().decode(text)
            } catch (_: IllegalArgumentException) {
                return null
            }
            return bytes.takeIf { it.size == 32 && Base64.getUrlEncoder().withoutPadding().encodeToString(it) == text }
        }
    }
}

/** A request whose envelope and MAC verified; its nonce is not reserved until [ForwardedIdentityVerifier.reserve]. */
internal class ForwardedIdentityCandidate(
    val envelope: ForwardedIdentityEnvelope,
    /** The covered headers by lowercase name, with outer whitespace removed, exactly as they were signed. */
    val headers: Map<String, String>
)

/**
 * Verifies the AuthProxy signed forwarded identity, versions v1 and v3, exactly as Arc on .NET does: HMAC-SHA256 over the
 * canonical bytes of the audience, key, timestamp, nonce, method, escaped path and every covered header, with a freshness
 * window of 60 seconds back and 30 seconds ahead and process-local replay detection. v3 also covers the rehearsal, the
 * availability overrides and the override permission AuthProxy wrote.
 *
 * Rejections carry no reason: the caller learns nothing about why a credential was refused.
 */
internal class ForwardedIdentityVerifier(
    private val audience: String,
    private val keys: Map<String, ByteArray>,
    private val tenantHeader: String?,
    private val clock: Clock = Clock.systemUTC(),
    private val replays: ForwardedIdentityReplayCache = ForwardedIdentityReplayCache()
) {
    private val tenantHeaderName = tenantHeader?.lowercase(Locale.ROOT)

    /**
     * Whether [headers] (lowercase names) carry a forwarded-identity credential: the signature, a principal header or an
     * on-behalf header.
     */
    fun hasCredential(headers: Map<String, List<String>>): Boolean = headers.keys.any { name ->
        name == FORWARDED_IDENTITY_SIGNATURE_HEADER || name.startsWith(CLIENT_PRINCIPAL_HEADER) || name.startsWith(ON_BEHALF_HEADER_PREFIX)
    }

    /**
     * Verifies the envelope and the MAC of a request with [method], the raw escaped [rawTarget] and the host-observed
     * [headers] by lowercase name. `null` when it does not verify.
     */
    fun verify(method: String, rawTarget: String?, headers: Map<String, List<String>>): ForwardedIdentityCandidate? {
        val signature = headers[FORWARDED_IDENTITY_SIGNATURE_HEADER]?.singleOrNull() ?: return null
        val envelope = ForwardedIdentityEnvelope.parse(signature) ?: return null
        val (canonical, covered) = canonicalize(method, rawTarget, headers, envelope) ?: return null
        val now = clock.instant().epochSecond
        if (envelope.timestamp < now - 60 || envelope.timestamp > now + 30) return null
        val key = keys[envelope.keyId] ?: return null
        val mac = Mac.getInstance(HMAC).apply { init(SecretKeySpec(key, HMAC)) }.doFinal(canonical)
        if (!MessageDigest.isEqual(mac, envelope.mac)) return null
        return ForwardedIdentityCandidate(envelope, covered)
    }

    /** Reserves the nonce of [candidate] once its identity bindings succeeded; false when it was seen before. */
    fun reserve(candidate: ForwardedIdentityCandidate): Boolean =
        replays.tryReserve(audience, candidate.envelope, clock.instant().epochSecond)

    private fun canonicalize(
        method: String,
        rawTarget: String?,
        headers: Map<String, List<String>>,
        envelope: ForwardedIdentityEnvelope
    ): Pair<ByteArray, Map<String, String>>? {
        if (method.isEmpty() || method.any { !isToken(it) || it.isLowerCase() }) return null
        val path = canonicalPath(rawTarget) ?: return null
        val names = headers.keys.filter { it != FORWARDED_IDENTITY_SIGNATURE_HEADER && isCovered(it, envelope) }.sorted()
        if (names.size > 64) return null
        val canonical = StringBuilder("$CANONICAL_PREFIX${envelope.version}\n")
        listOf(audience, envelope.keyId, envelope.timestampText, envelope.nonce, method, path, names.size.toString())
            .forEach { canonical.append(frame(it)) }
        val covered = LinkedHashMap<String, String>()
        for (name in names) {
            val original = headers.getValue(name).singleOrNull() ?: return null
            if (name.any { !isToken(it) }) return null
            val value = original.trim(' ', '\t')
            if (value.any { it < ' ' || it.code >= 127 }) return null
            canonical.append(frame(name)).append(frame(value))
            if (canonical.length > MAX_CANONICAL) return null
            covered[name] = value
        }
        if (listOf(CLIENT_PRINCIPAL_HEADER, CLIENT_PRINCIPAL_ID_HEADER, CLIENT_PRINCIPAL_NAME_HEADER).any { covered[it].isNullOrEmpty() }) return null
        val bytes = canonical.toString().toByteArray(StandardCharsets.UTF_8)
        return if (bytes.size > MAX_CANONICAL) null else bytes to covered
    }

    private fun isCovered(name: String, envelope: ForwardedIdentityEnvelope): Boolean =
        name.startsWith(CLIENT_PRINCIPAL_HEADER) ||
            name.startsWith(ON_BEHALF_HEADER_PREFIX) ||
            name in FIXED_COVERED ||
            name == tenantHeaderName ||
            (envelope.coversRehearsal && name in REHEARSAL_COVERED)

    companion object {
        private const val HMAC = "HmacSHA256"
        private const val CANONICAL_PREFIX = "Cratis.AuthProxy.ForwardedIdentity."
        private const val MAX_CANONICAL = 32768
        private const val EXTENDED_VALUE_PREFIX = "UTF-8''"
        private val FIXED_COVERED = setOf(
            "x-cratis-token-client-id",
            "x-cratis-token-scope",
            "x-cratis-tenant-id",
            "tenant-id",
            "x-cratis-microservice",
            "service-id"
        )
        private val REHEARSAL_COVERED = setOf(REHEARSAL_HEADER, AVAILABILITY_OVERRIDES_HEADER, AVAILABILITY_OVERRIDE_PERMISSION_HEADER)

        /** `F(s)`: the UTF-8 byte count of [value], a colon, the value and a line feed. */
        fun frame(value: String): String = "${value.toByteArray(StandardCharsets.UTF_8).size}:$value\n"

        /**
         * The path of the raw origin-form [rawTarget] as it is signed: up to `?`, with only the hexadecimal digits of percent
         * escapes uppercased. `null` when the target is not a valid origin-form path.
         */
        fun canonicalPath(rawTarget: String?): String? {
            if (rawTarget.isNullOrEmpty() || rawTarget[0] != '/' || rawTarget.any { it <= ' ' || it.code >= 127 || it == '#' }) return null
            val path = rawTarget.substringBefore('?').toCharArray()
            var index = 0
            while (index < path.size) {
                if (path[index] == '%') {
                    if (index + 2 >= path.size || !isHex(path[index + 1]) || !isHex(path[index + 2])) return null
                    path[index + 1] = path[index + 1].uppercaseChar()
                    path[index + 2] = path[index + 2].uppercaseChar()
                    index += 2
                }
                index++
            }
            return String(path)
        }

        /**
         * Decodes an identity header value AuthProxy may send in RFC 8187 form (`UTF-8''` and percent-encoded UTF-8); every
         * other value is returned as it is. `null` when the value carries the prefix but is not validly encoded.
         */
        fun decodeHeaderValue(value: String): String? {
            if (!value.regionMatches(0, EXTENDED_VALUE_PREFIX, 0, EXTENDED_VALUE_PREFIX.length, ignoreCase = true)) return value
            val encoded = value.substring(EXTENDED_VALUE_PREFIX.length)
            val octets = java.io.ByteArrayOutputStream()
            var index = 0
            while (index < encoded.length) {
                val character = encoded[index]
                if (character == '%') {
                    if (index + 2 >= encoded.length || !isHex(encoded[index + 1]) || !isHex(encoded[index + 2])) return null
                    octets.write(encoded.substring(index + 1, index + 3).toInt(16))
                    index += 3
                } else {
                    if (character.code > 127) return null
                    octets.write(character.code)
                    index++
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

        private fun isHex(character: Char): Boolean = character in '0'..'9' || character in 'a'..'f' || character in 'A'..'F'

        private fun isToken(character: Char): Boolean =
            character in 'a'..'z' || character in 'A'..'Z' || character in '0'..'9' || character in "!#$%&'*+-.^_`|~"
    }
}

/**
 * The verifier [properties] configure, for a host whose tenant header is [tenantHeader]. Throws [IllegalStateException]
 * naming what is wrong, never a secret, when the configuration is not valid.
 */
internal fun forwardedIdentityVerifier(properties: ArcForwardedIdentityProperties, tenantHeader: String?): ForwardedIdentityVerifier {
    val audience = properties.audience
    check(!audience.isNullOrBlank() && audience.length <= 128 && audience.all { it in ' '..'~' }) {
        "cratis.arc.forwarded-identity.audience must be 1 to 128 printable ASCII characters."
    }
    val configured = properties.keys
    check(configured.size in 1..8) { "cratis.arc.forwarded-identity.keys must hold 1 to 8 keys; found ${configured.size}." }
    val keys = LinkedHashMap<String, ByteArray>()
    configured.forEachIndexed { index, key ->
        val id = key.keyId
        check(id != null && ForwardedIdentityEnvelope.isKeyId(id)) {
            "cratis.arc.forwarded-identity.keys[$index].key-id must match [A-Za-z0-9_-]{1,64}."
        }
        val secret = key.secretBase64
        val bytes = secret?.takeIf { it.length == 44 }?.let {
            try {
                Base64.getDecoder().decode(it)
            } catch (_: IllegalArgumentException) {
                null
            }
        }
        check(bytes != null && bytes.size == 32 && Base64.getEncoder().encodeToString(bytes) == secret) {
            "cratis.arc.forwarded-identity.keys[$index].secret-base64 must be exactly 32 random bytes, standard-base64 encoded."
        }
        check(keys.put(id, bytes) == null) { "cratis.arc.forwarded-identity.keys holds the key id '$id' more than once." }
    }
    return ForwardedIdentityVerifier(audience, keys, tenantHeader)
}

/**
 * Process-local replay detection for forwarded-identity nonces: each `(audience, key, nonce)` is held through its timestamp
 * plus 60 seconds. A full cache fails closed rather than evicting a live entry.
 */
internal class ForwardedIdentityReplayCache(private val capacity: Int = 100_000) {
    private val entries = HashMap<String, Long>()

    @Synchronized
    fun tryReserve(audience: String, envelope: ForwardedIdentityEnvelope, now: Long): Boolean {
        val key = "$audience\n${envelope.keyId}\n${envelope.nonce}"
        val expiry = entries[key]
        if (expiry != null && expiry >= now) return false
        if (entries.size >= capacity) entries.values.removeIf { it < now }
        if (entries.size >= capacity) return false
        entries[key] = envelope.timestamp + 60
        return true
    }
}
