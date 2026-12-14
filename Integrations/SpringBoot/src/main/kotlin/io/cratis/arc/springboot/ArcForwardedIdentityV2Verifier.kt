// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.time.Clock
import java.util.Base64
import tools.jackson.core.StreamReadConstraints
import tools.jackson.core.StreamReadFeature
import tools.jackson.core.json.JsonFactory
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/** Fixed, safe-to-log refusal reasons of the signed forwarded identity v2 verifier, named as the shared vectors name them. */
internal enum class ForwardedIdentityV2Rejection {
    /** Malformed envelope encoding. */
    FORMAT,

    /** Unsupported envelope version. */
    VERSION,

    /** Timestamp outside the freshness window. */
    FRESHNESS,

    /** Unrecognized signing key. */
    KEY,

    /** Invalid request binding (audience, method or target). */
    REQUEST,

    /** Invalid covered headers. */
    HEADERS,

    /** Canonical input exceeds a bound. */
    BOUNDS,

    /** Signature verification failed. */
    SIGNATURE,

    /** Invalid principal or subject binding. */
    IDENTITY,

    /** Invalid signed credential metadata. */
    METADATA,

    /** Bearer coverage or verification failed. */
    CREDENTIAL,

    /** Replay reservation unavailable. */
    STORE,

    /** Nonce previously reserved. */
    REPLAY,

    /** The immediate TLS peer was not an admitted forwarding hop. */
    HOP;

    /** The lowercase wire form the shared vectors use. */
    val wire: String get() = name.lowercase()
}

/** Thrown internally to stop verification with a fixed [reason]; never escapes the verifier. */
internal class ForwardedIdentityV2Refused(val reason: ForwardedIdentityV2Rejection) : RuntimeException(null, null, false, false)

internal fun refuse(reason: ForwardedIdentityV2Rejection): Nothing = throw ForwardedIdentityV2Refused(reason)

/** One host-observed header of a v2 request snapshot. */
internal data class ForwardedIdentityV2Header(val name: String, val value: String)

/**
 * An immutable snapshot of what the host observed of a request: the [method], the raw origin-form [rawTarget], the
 * [headers] (repeated names appear repeatedly), whether the request is replay-sensitive and whether the immediate peer
 * was an admitted forwarding hop.
 */
internal class ForwardedIdentityV2Request(
    val method: String,
    val rawTarget: String,
    headers: List<ForwardedIdentityV2Header>,
    val replaySensitive: Boolean,
    val authenticatedHop: Boolean
) {
    val headers: List<ForwardedIdentityV2Header> = java.util.Collections.unmodifiableList(ArrayList(headers))
}

/** The trusted configuration of one receiving resource. */
internal class ForwardedIdentityV2Settings(
    val audience: String,
    val realmIssuer: String,
    val tenantHeader: String?,
    keys: Map<String, ForwardedIdentityV2PublicKey>
) {
    val keys: Map<String, ForwardedIdentityV2PublicKey> = java.util.Collections.unmodifiableMap(LinkedHashMap(keys))
}

/** A configured P-256 public key bound to its key identifier. */
internal class ForwardedIdentityV2PublicKey private constructor(private val key: ECPublicKey) {
    fun verify(bytes: ByteArray, signature: ByteArray): Boolean = try {
        Signature.getInstance("SHA256withECDSAinP1363Format").run {
            initVerify(key)
            update(bytes)
            verify(signature)
        }
    } catch (_: java.security.GeneralSecurityException) {
        // Invalid scalars are a uniform signature refusal.
        false
    }

    companion object {
        private val P256_ORDER = BigInteger("FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551", 16)

        /** Imports a public-only P-256 key from [pem]; anything else throws [IllegalArgumentException] naming [keyId]. */
        fun fromPem(keyId: String, pem: String?): ForwardedIdentityV2PublicKey {
            require(ForwardedIdentityV2Envelope.isKeyId(keyId) && !pem.isNullOrBlank() && !pem.contains("PRIVATE KEY")) {
                "Forwarded identity v2 key '$keyId' requires a named P-256 public key."
            }
            val body = Regex("-----BEGIN PUBLIC KEY-----([A-Za-z0-9+/=\\s]+)-----END PUBLIC KEY-----").find(pem)?.groupValues?.get(1)
            val key = try {
                requireNotNull(body)
                KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getMimeDecoder().decode(body))) as ECPublicKey
            } catch (_: Exception) {
                throw IllegalArgumentException("Forwarded identity v2 key '$keyId': the public key PEM could not be imported.")
            }
            require(key.params.order == P256_ORDER && key.params.curve.field.fieldSize == 256) {
                "Forwarded identity v2 key '$keyId' requires a named P-256 public key."
            }
            return ForwardedIdentityV2PublicKey(key)
        }
    }
}

/** A parsed `v2.<kid>.<ts>.<nonce>.<sig>` envelope. */
internal class ForwardedIdentityV2Envelope(val parts: List<String>, val keyId: String, val timestamp: Long, val signature: ByteArray) {
    val nonce: String get() = parts[3]

    companion object {
        private val keyIdPattern = Regex("^[A-Za-z0-9_-]{1,64}$")
        private val base64UrlPattern = Regex("^[A-Za-z0-9_-]+$")

        fun isKeyId(value: String): Boolean = keyIdPattern.matches(value)

        /** The envelope [text] holds; throws [ForwardedIdentityV2Refused] when it is not exactly a valid v2 envelope. */
        fun parse(text: String): ForwardedIdentityV2Envelope {
            if (text.isEmpty() || text.length > 256 || text.any { it.code <= 32 || it.code >= 127 }) refuse(ForwardedIdentityV2Rejection.FORMAT)
            val parts = text.split('.')
            if (parts.size != 5) refuse(ForwardedIdentityV2Rejection.FORMAT)
            if (parts[0] != "v2") refuse(ForwardedIdentityV2Rejection.VERSION)
            val timestamp = unsigned(parts[2])
            if (!isKeyId(parts[1]) || timestamp == null) refuse(ForwardedIdentityV2Rejection.FORMAT)
            decodeUrl(parts[3], 16)
            return ForwardedIdentityV2Envelope(parts, parts[1], timestamp, decodeUrl(parts[4], 64))
        }

        /** Decodes canonical unpadded base64url of exactly [size] bytes; otherwise refuses with [ForwardedIdentityV2Rejection.FORMAT]. */
        fun decodeUrl(value: String, size: Int): ByteArray {
            if (!base64UrlPattern.matches(value) || value.length != (size * 8 + 5) / 6) refuse(ForwardedIdentityV2Rejection.FORMAT)
            val bytes = try {
                Base64.getUrlDecoder().decode(value)
            } catch (_: IllegalArgumentException) {
                refuse(ForwardedIdentityV2Rejection.FORMAT)
            }
            if (bytes.size != size || Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) != value) {
                refuse(ForwardedIdentityV2Rejection.FORMAT)
            }
            return bytes
        }

        /** An unsigned canonical decimal of at most 19 digits that fits a signed 64-bit integer, or `null`. */
        fun unsigned(value: String): Long? {
            if (value.isEmpty() || value.length > 19 || value.any { it !in '0'..'9' }) return null
            val number = value.toLongOrNull() ?: return null
            return if (number.toString() == value) number else null
        }
    }
}

/** Builds the exact canonical signing input of a v2 request and the covered headers it signs. */
internal object ForwardedIdentityV2Canonicalization {
    private const val PREFIX = "Cratis.AuthProxy.ForwardedIdentity.v2\n"
    private const val TOKEN_SYMBOLS = "!#$%&'*+-.^_`|~"
    private const val MAX_HEADERS = 64
    private const val MAX_BYTES = 32768
    private val requiredHeaders = listOf("x-ms-client-principal", "x-ms-client-principal-id", "x-ms-client-principal-name")

    class Canonical(val bytes: ByteArray, val headers: Map<String, String>)

    fun create(settings: ForwardedIdentityV2Settings, request: ForwardedIdentityV2Request, parts: List<String>): Canonical {
        checkAudience(settings.audience)
        if (request.method.isEmpty() || request.method.any { !(it in 'A'..'Z' || it in '0'..'9' || TOKEN_SYMBOLS.contains(it)) }) {
            refuse(ForwardedIdentityV2Rejection.REQUEST)
        }
        val path = canonicalPath(request.rawTarget)
        val headers = coveredHeaders(request, settings.tenantHeader)
        val stream = ByteArrayOutputStream()
        stream.write(PREFIX.toByteArray(StandardCharsets.UTF_8))
        listOf(settings.audience, parts[1], parts[2], parts[3], request.method, path, headers.size.toString()).forEach { frame(stream, it) }
        headers.forEach { (name, value) ->
            frame(stream, name)
            frame(stream, value)
        }
        return Canonical(stream.toByteArray(), headers)
    }

    private fun checkAudience(audience: String) {
        val valid = audience.length in 1..64 && audience[0] in 'a'..'z' &&
            audience.all { it in 'a'..'z' || it in '0'..'9' || it == '-' } &&
            audience.split('-').none(String::isEmpty)
        if (!valid) refuse(ForwardedIdentityV2Rejection.REQUEST)
    }

    private fun coveredHeaders(request: ForwardedIdentityV2Request, tenantHeader: String?): Map<String, String> {
        // Ordinal ordering of the lowercase names, as the contract sorts them.
        val headers = java.util.TreeMap<String, String>()
        for (header in request.headers) {
            if (!ForwardedIdentityV2Headers.isCovered(header.name, tenantHeader)) continue
            val name = OrdinalIgnoreCase.lower(header.name)
            if (header.name.isEmpty() || header.name.any { !isAsciiLetterOrDigit(it) && !TOKEN_SYMBOLS.contains(it) }) {
                refuse(ForwardedIdentityV2Rejection.HEADERS)
            }
            val value = header.value.trim(' ', '\t')
            if (value.any { it.code < 32 || it.code > 126 } || headers.containsKey(name)) refuse(ForwardedIdentityV2Rejection.HEADERS)
            headers[name] = value
        }
        if (headers.size > MAX_HEADERS) refuse(ForwardedIdentityV2Rejection.BOUNDS)
        if (requiredHeaders.any { headers[it].isNullOrEmpty() }) refuse(ForwardedIdentityV2Rejection.HEADERS)
        return headers
    }

    private fun canonicalPath(target: String): String {
        if (!target.startsWith('/') || target.any { it.code < 33 || it.code > 126 || it == '#' }) refuse(ForwardedIdentityV2Rejection.REQUEST)
        val query = target.indexOf('?')
        val path = (if (query < 0) target else target.substring(0, query)).toCharArray()
        var index = 0
        while (index < path.size) {
            if (path[index] == '%') {
                if (index + 2 >= path.size || !isHex(path[index + 1]) || !isHex(path[index + 2])) refuse(ForwardedIdentityV2Rejection.REQUEST)
                path[index + 1] = path[index + 1].uppercaseChar()
                path[index + 2] = path[index + 2].uppercaseChar()
                index += 2
            }
            index++
        }
        return String(path)
    }

    private fun frame(stream: ByteArrayOutputStream, value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        stream.write("${bytes.size}:".toByteArray(StandardCharsets.US_ASCII))
        stream.write(bytes)
        stream.write(10)
        if (stream.size() > MAX_BYTES) refuse(ForwardedIdentityV2Rejection.BOUNDS)
    }

    private fun isHex(value: Char): Boolean = value in '0'..'9' || value in 'a'..'f' || value in 'A'..'F'

    internal fun isAsciiLetterOrDigit(value: Char): Boolean = value in 'a'..'z' || value in 'A'..'Z' || value in '0'..'9'
}

/** Strict decoding shared by the principal and context checks, with the same acceptance as the reference verifier. */
internal object ForwardedIdentityV2Decoding {
    private val mapper = JsonMapper.builder(
        JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(64).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION)
            .build()
    ).build()

    /**
     * Decodes standard base64 as the reference does: ASCII whitespace inside the value is ignored, padding is required
     * and only the standard alphabet is accepted. Throws [IllegalArgumentException] otherwise.
     */
    fun base64(value: String): ByteArray {
        val compact = value.filterNot { it == ' ' || it == '\t' || it == '\r' || it == '\n' }
        require(compact.length % 4 == 0)
        val padding = compact.length - compact.trimEnd('=').length
        require(padding <= 2 && compact.trimEnd('=').all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '+' || it == '/' })
        return Base64.getDecoder().decode(compact)
    }

    /** Decodes strict UTF-8; throws on malformed input. */
    fun utf8(bytes: ByteArray): String = StandardCharsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes))
        .toString()

    /** Parses one strict JSON document; throws on malformed input. */
    fun json(text: String): JsonNode = mapper.readTree(text) ?: throw IllegalArgumentException("Empty JSON document.")

    /** Decodes base64-encoded UTF-8 JSON. */
    fun base64Json(value: String): JsonNode = json(utf8(base64(value)))
}

/** Validates the client principal of a verified request and its binding to the principal identifier and subject. */
internal object ForwardedIdentityV2Principal {
    private val subjectPattern = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")

    fun validate(headers: Map<String, String>) {
        try {
            val root = ForwardedIdentityV2Decoding.base64Json(headers.getValue("x-ms-client-principal"))
            val subject = readSubject(root)
            val id = decodeSubject(headers.getValue("x-ms-client-principal-id"))
            if (id != subject) refuse(ForwardedIdentityV2Rejection.IDENTITY)
            val kind = headers["x-cratis-credential-kind"]
            val service = kind == "machine-principal" || kind == "workload"
            if (!service && !subjectPattern.matches(id)) refuse(ForwardedIdentityV2Rejection.IDENTITY)
            val explicitSubject = headers["x-cratis-subject"]
            if (!service && !explicitSubject.isNullOrEmpty() && explicitSubject != id) refuse(ForwardedIdentityV2Rejection.IDENTITY)
        } catch (refused: ForwardedIdentityV2Refused) {
            throw refused
        } catch (_: Exception) {
            refuse(ForwardedIdentityV2Rejection.IDENTITY)
        }
    }

    private fun readSubject(root: JsonNode): String {
        if (!root.isObject) refuse(ForwardedIdentityV2Rejection.IDENTITY)
        val subject = root.get("userId")
        if (subject == null || !subject.isString || subject.stringValue().isBlank()) refuse(ForwardedIdentityV2Rejection.IDENTITY)
        val roles = root.get("userRoles")
        if (roles == null || !roles.isArray || roles.any { !it.isString || it.stringValue().isBlank() }) refuse(ForwardedIdentityV2Rejection.IDENTITY)
        val claims = root.get("claims")
        if (claims == null || !claims.isArray || claims.any { !validClaim(it) }) refuse(ForwardedIdentityV2Rejection.IDENTITY)
        return subject.stringValue()
    }

    private fun validClaim(claim: JsonNode): Boolean {
        if (!claim.isObject) return false
        val type = claim.get("typ")
        val value = claim.get("val")
        return type != null && type.isString && type.stringValue().isNotBlank() && value != null && value.isString
    }

    // An RFC 8187 `UTF-8''` value is percent-decoded to UTF-8; anything else is the identifier itself.
    private fun decodeSubject(id: String): String {
        if (!id.regionMatches(0, "UTF-8''", 0, 7, ignoreCase = true)) return id
        val bytes = ByteArrayOutputStream()
        var index = 7
        while (index < id.length) {
            val character = id[index]
            if (character != '%') {
                bytes.write(character.code and 0xFF)
                index++
                continue
            }
            if (index + 2 >= id.length || !isHex(id[index + 1]) || !isHex(id[index + 2])) refuse(ForwardedIdentityV2Rejection.IDENTITY)
            bytes.write(id.substring(index + 1, index + 3).toInt(16))
            index += 3
        }
        return ForwardedIdentityV2Decoding.utf8(bytes.toByteArray())
    }

    private fun isHex(value: Char): Boolean = value in '0'..'9' || value in 'a'..'f' || value in 'A'..'F'
}

/** The credential kinds of the verified-caller contract, by their exact wire values. */
internal enum class ForwardedCredentialKind(val wire: String, val claimValue: String) {
    BROWSER_SESSION("browser-session", "BrowserSession"),
    OAUTH_GRANT("oauth-grant", "OAuthGrant"),
    PERSONAL_ACCESS_TOKEN("pat", "PersonalAccessToken"),
    ON_BEHALF_SESSION("on-behalf-session", "OnBehalfSession"),
    MACHINE_PRINCIPAL("machine-principal", "MachinePrincipal"),
    WORKLOAD("workload", "Workload");

    val isService: Boolean get() = this == MACHINE_PRINCIPAL || this == WORKLOAD

    companion object {
        fun parse(value: String): ForwardedCredentialKind =
            entries.firstOrNull { it.wire == value } ?: refuse(ForwardedIdentityV2Rejection.METADATA)
    }
}

/** A verified DPoP sender binding, or none. */
internal class ForwardedSenderBinding(val keyThumbprint: String?, val proofId: String?) {
    val isBound: Boolean get() = keyThumbprint != null
}

/** The current actor acting for the person. */
internal class ForwardedActor(val issuer: String, val subject: String)

/** The signed credential metadata of a verified v2 request. */
internal class ForwardedIdentityV2Context(
    val credentialKind: ForwardedCredentialKind,
    val credentialId: String,
    val issuer: String?,
    val subject: String?,
    val idp: String?,
    val authTime: Long?,
    val acr: String?,
    val amr: List<String>?,
    val actor: ForwardedActor?,
    val grantId: String?,
    val policyEpoch: Long?,
    val senderBinding: ForwardedSenderBinding,
    val forwardedTokenHash: String?,
    val tenantTargets: List<String>,
    val tokenScope: String?,
    val tokenClientId: String?
) {
    companion object {
        private val personFields = listOf(
            "x-cratis-issuer", "x-cratis-subject", "x-cratis-idp", "x-cratis-auth-time", "x-cratis-acr", "x-cratis-amr", "x-cratis-act"
        )
        private val optionalFields = listOf(
            "x-cratis-idp", "x-cratis-auth-time", "x-cratis-acr", "x-cratis-amr", "x-cratis-act", "x-cratis-grant-id", "x-cratis-policy-epoch"
        )
        private val numericDate = Regex("^-?(0|[1-9][0-9]*)$")

        fun create(headers: Map<String, String>, realmIssuer: String, tenantHeader: String?): ForwardedIdentityV2Context = try {
            val kind = ForwardedCredentialKind.parse(required(headers, "x-cratis-credential-kind"))
            val credentialId = required(headers, "x-cratis-credential-id")
            checkPersonFields(headers, kind.isService, realmIssuer)
            checkOptionalFields(headers)
            val methods = readMethods(headers)
            val actor = readActor(headers, kind)
            val binding = readBinding(required(headers, "x-cratis-sender-binding"))
            val epoch = headers["x-cratis-policy-epoch"]
            ForwardedIdentityV2Context(
                kind,
                credentialId,
                headers["x-cratis-issuer"],
                headers["x-cratis-subject"],
                headers["x-cratis-idp"],
                if (kind.isService) null else headers.getValue("x-cratis-auth-time").toLong(),
                headers["x-cratis-acr"],
                methods,
                actor,
                headers["x-cratis-grant-id"],
                epoch?.toLong(),
                binding,
                headers["x-cratis-forwarded-token-sha256"],
                tenantTargets(headers, tenantHeader),
                headers["x-cratis-token-scope"],
                headers["x-cratis-token-client-id"]
            )
        } catch (refused: ForwardedIdentityV2Refused) {
            throw refused
        } catch (_: Exception) {
            refuse(ForwardedIdentityV2Rejection.METADATA)
        }

        private fun tenantTargets(headers: Map<String, String>, tenantHeader: String?): List<String> =
            listOfNotNull("x-cratis-tenant-id", "tenant-id", tenantHeader?.let(OrdinalIgnoreCase::lower))
                .distinct()
                .mapNotNull(headers::get)

        private fun checkPersonFields(headers: Map<String, String>, service: Boolean, realmIssuer: String) {
            if (service) {
                if (personFields.any(headers::containsKey)) refuse(ForwardedIdentityV2Rejection.METADATA)
                return
            }
            if (required(headers, "x-cratis-issuer") != realmIssuer) refuse(ForwardedIdentityV2Rejection.METADATA)
            required(headers, "x-cratis-subject")
            required(headers, "x-cratis-idp")
            if (!isNumericDate(required(headers, "x-cratis-auth-time"))) refuse(ForwardedIdentityV2Rejection.METADATA)
            required(headers, "x-cratis-acr")
        }

        private fun checkOptionalFields(headers: Map<String, String>) {
            if (optionalFields.any { headers[it]?.isEmpty() == true }) refuse(ForwardedIdentityV2Rejection.METADATA)
            val epoch = headers["x-cratis-policy-epoch"]
            if (epoch != null && ForwardedIdentityV2Envelope.unsigned(epoch) == null) refuse(ForwardedIdentityV2Rejection.METADATA)
        }

        private fun readMethods(headers: Map<String, String>): List<String>? {
            val methods = headers["x-cratis-amr"] ?: return null
            val root = ForwardedIdentityV2Decoding.base64Json(methods)
            if (!root.isArray || root.any { !it.isString || it.stringValue().isBlank() }) refuse(ForwardedIdentityV2Rejection.METADATA)
            val values = ArrayList<String>()
            root.forEach { values.add(it.stringValue()) }
            return java.util.Collections.unmodifiableList(values)
        }

        private fun readActor(headers: Map<String, String>, kind: ForwardedCredentialKind): ForwardedActor? {
            if (kind == ForwardedCredentialKind.ON_BEHALF_SESSION) required(headers, "x-cratis-act")
            val actor = headers["x-cratis-act"] ?: return null
            val root = ForwardedIdentityV2Decoding.base64Json(actor)
            checkActor(root, 0)
            required(headers, "x-cratis-grant-id")
            return ForwardedActor(root.get("iss").stringValue(), root.get("sub").stringValue())
        }

        private fun checkActor(actor: JsonNode, depth: Int) {
            val valid = depth <= 8 && actor.isObject && stringField(actor, "iss") && stringField(actor, "sub") &&
                actor.propertyNames().all { it == "iss" || it == "sub" || it == "act" }
            if (!valid) refuse(ForwardedIdentityV2Rejection.METADATA)
            actor.get("act")?.let { checkActor(it, depth + 1) }
        }

        private fun readBinding(binding: String): ForwardedSenderBinding {
            if (binding == "none") return ForwardedSenderBinding(null, null)
            val evidence = ForwardedIdentityV2Decoding.base64Json(binding)
            if (!evidence.isObject || evidence.size() != 2 || !stringField(evidence, "jkt") || !stringField(evidence, "jti")) {
                refuse(ForwardedIdentityV2Rejection.METADATA)
            }
            try {
                ForwardedIdentityV2Envelope.decodeUrl(evidence.get("jkt").stringValue(), 32)
            } catch (_: ForwardedIdentityV2Refused) {
                refuse(ForwardedIdentityV2Rejection.METADATA)
            }
            return ForwardedSenderBinding(evidence.get("jkt").stringValue(), evidence.get("jti").stringValue())
        }

        private fun required(headers: Map<String, String>, name: String): String =
            headers[name]?.takeIf(String::isNotEmpty) ?: refuse(ForwardedIdentityV2Rejection.METADATA)

        private fun stringField(element: JsonNode, name: String): Boolean {
            val value = element.get(name)
            return value != null && value.isString && value.stringValue().isNotBlank()
        }

        private fun isNumericDate(value: String): Boolean =
            numericDate.matches(value) && value != "-0" && value.toLongOrNull() != null
    }
}

/** Binds a forwarded `Authorization` bearer to the envelope and has its own verifier verify it. */
internal object ForwardedBearerBinding {
    private val patNamespace = Regex("^[a-z0-9-]+_pat_", RegexOption.IGNORE_CASE)

    fun bind(request: ForwardedIdentityV2Request, context: ForwardedIdentityV2Context, verifier: ForwardedBearerVerifier?): VerifiedForwardedBearer? {
        val authorization = request.headers.filter { OrdinalIgnoreCase.equals(it.name, "Authorization") }
        if (authorization.isEmpty()) {
            if (context.forwardedTokenHash != null) refuse(ForwardedIdentityV2Rejection.CREDENTIAL)
            return null
        }
        val hash = context.forwardedTokenHash
        if (authorization.size != 1 || hash == null || !authorization[0].value.regionMatches(0, "Bearer ", 0, 7, ignoreCase = true)) {
            refuse(ForwardedIdentityV2Rejection.CREDENTIAL)
        }
        val token = authorization[0].value.substring(7)
        checkHash(token, hash)
        val inPatNamespace = patNamespace.containsMatchIn(token)
        if (inPatNamespace && context.credentialKind != ForwardedCredentialKind.PERSONAL_ACCESS_TOKEN) refuse(ForwardedIdentityV2Rejection.CREDENTIAL)
        val kind = if (inPatNamespace) ForwardedBearerKind.PERSONAL_ACCESS_TOKEN else ForwardedBearerKind.OAUTH
        val result = try {
            verifier?.verify(kind, authorization[0].value)
        } catch (_: Exception) {
            null
        }
        if (result == null || result.kind != kind || result.issuer != (context.issuer ?: "") || result.subject != (context.subject ?: "")) {
            refuse(ForwardedIdentityV2Rejection.CREDENTIAL)
        }
        return result
    }

    private fun checkHash(token: String, hash: String) {
        val unpadded = token.trimEnd('=')
        if (unpadded.isEmpty() || unpadded.any { !ForwardedIdentityV2Canonicalization.isAsciiLetterOrDigit(it) && it !in "-._~+/" }) {
            refuse(ForwardedIdentityV2Rejection.CREDENTIAL)
        }
        val expected = try {
            ForwardedIdentityV2Envelope.decodeUrl(hash, 32)
        } catch (_: ForwardedIdentityV2Refused) {
            refuse(ForwardedIdentityV2Rejection.CREDENTIAL)
        }
        val actual = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(StandardCharsets.UTF_8))
        if (!MessageDigest.isEqual(expected, actual)) refuse(ForwardedIdentityV2Rejection.CREDENTIAL)
    }
}

/** Either a verified context (with an independently verified bearer, if one was forwarded) or a fixed refusal. */
internal class ForwardedIdentityV2Verification private constructor(
    val context: ForwardedIdentityV2Context?,
    val headers: Map<String, String>,
    val bearer: VerifiedForwardedBearer?,
    val rejection: ForwardedIdentityV2Rejection?
) {
    companion object {
        fun accepted(context: ForwardedIdentityV2Context, headers: Map<String, String>, bearer: VerifiedForwardedBearer?) =
            ForwardedIdentityV2Verification(context, headers, bearer, null)

        fun rejected(reason: ForwardedIdentityV2Rejection) = ForwardedIdentityV2Verification(null, emptyMap(), null, reason)
    }
}

/**
 * Verifies the AuthProxy signed forwarded identity v2 as Arc on .NET does: an admitted hop, the ES256 envelope over the
 * canonical bytes of the audience, key, timestamp, nonce, method, escaped path and every covered header, a timestamp from
 * 60 seconds back to 30 seconds ahead, the principal and its subject binding, the credential metadata, the forwarded
 * bearer binding and, for a replay-sensitive request, a nonce reservation in the configured store.
 */
internal class ForwardedIdentityV2Verifier(
    private val nonces: ForwardedIdentityNonceStore,
    private val bearers: ForwardedBearerVerifier?,
    private val clock: Clock = Clock.systemUTC()
) {
    fun verify(settings: ForwardedIdentityV2Settings, request: ForwardedIdentityV2Request): ForwardedIdentityV2Verification {
        if (!request.authenticatedHop) return ForwardedIdentityV2Verification.rejected(ForwardedIdentityV2Rejection.HOP)
        return try {
            val envelope = readEnvelope(request)
            val now = clock.instant().epochSecond
            if (envelope.timestamp < now - 60 || envelope.timestamp - 30 > now) refuse(ForwardedIdentityV2Rejection.FRESHNESS)
            val key = settings.keys[envelope.keyId] ?: refuse(ForwardedIdentityV2Rejection.KEY)
            val canonical = ForwardedIdentityV2Canonicalization.create(settings, request, envelope.parts)
            if (!key.verify(canonical.bytes, envelope.signature)) refuse(ForwardedIdentityV2Rejection.SIGNATURE)
            ForwardedIdentityV2Principal.validate(canonical.headers)
            val context = ForwardedIdentityV2Context.create(canonical.headers, settings.realmIssuer, settings.tenantHeader)
            val bearer = ForwardedBearerBinding.bind(request, context, bearers)
            if (request.replaySensitive) reserve(settings.audience, envelope, now)
            ForwardedIdentityV2Verification.accepted(context, canonical.headers, bearer)
        } catch (refused: ForwardedIdentityV2Refused) {
            ForwardedIdentityV2Verification.rejected(refused.reason)
        }
    }

    private fun readEnvelope(request: ForwardedIdentityV2Request): ForwardedIdentityV2Envelope {
        val signatures = request.headers.filter { OrdinalIgnoreCase.equals(it.name, ForwardedIdentityV2Headers.SIGNATURE_HEADER) }
        if (signatures.size != 1) refuse(ForwardedIdentityV2Rejection.FORMAT)
        return ForwardedIdentityV2Envelope.parse(signatures[0].value)
    }

    private fun reserve(audience: String, envelope: ForwardedIdentityV2Envelope, now: Long) {
        val reservation = try {
            nonces.reserve(audience, envelope.keyId, envelope.nonce, envelope.timestamp, now)
        } catch (_: Exception) {
            refuse(ForwardedIdentityV2Rejection.STORE)
        }
        if (reservation == ForwardedIdentityNonceReservation.REPLAYED) refuse(ForwardedIdentityV2Rejection.REPLAY)
        if (reservation != ForwardedIdentityNonceReservation.RESERVED) refuse(ForwardedIdentityV2Rejection.STORE)
    }
}
