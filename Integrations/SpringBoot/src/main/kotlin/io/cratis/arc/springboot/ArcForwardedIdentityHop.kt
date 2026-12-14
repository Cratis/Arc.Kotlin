// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import jakarta.servlet.http.HttpServletRequest
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.security.cert.CertPathBuilder
import java.security.cert.CertStore
import java.security.cert.CertificateFactory
import java.security.cert.CollectionCertStoreParameters
import java.security.cert.PKIXBuilderParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509CertSelector
import java.security.cert.X509Certificate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Date
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/** Why a forwarding hop was or was not admitted. */
internal enum class ForwardedIdentityHopAdmission {
    /** Client-certificate admission is not required; v1 and v3 requests are accepted from any peer. */
    NOT_REQUIRED,

    /** The immediate peer presented a trusted client certificate with an allowed DNS name. */
    AUTHENTICATED,

    /** The connection carries no transport certificate: it is not TLS. */
    NO_TRANSPORT_CERTIFICATE,

    /** The TLS peer presented no client certificate. */
    NO_CLIENT_CERTIFICATE,

    /** The client certificate does not chain to a configured authority, is not valid now, or is not for client authentication. */
    UNTRUSTED_CERTIFICATE,

    /** The client certificate is trusted but names none of the allowed DNS names. */
    UNEXPECTED_IDENTITY
}

/** The client-certificate admission settings, read once from `cratis.arc.forwarded-identity.client-certificate`. */
internal class ForwardedIdentityClientCertificateSettings(
    val required: Boolean,
    val trustedCertificateAuthoritiesPath: String?,
    allowedDnsNames: List<String>,
    val reloadInterval: Duration
) {
    val allowedDnsNames: List<String> = java.util.Collections.unmodifiableList(ArrayList(allowedDnsNames))

    /** Whether the settings name a bundle, a DNS allowlist without wildcards and a reload interval of at least 5 seconds. */
    val isConfigured: Boolean
        get() = !trustedCertificateAuthoritiesPath.isNullOrBlank() && reloadInterval >= MINIMUM_RELOAD &&
            allowedDnsNames.isNotEmpty() && allowedDnsNames.all { it.isNotBlank() && !it.contains('*') }

    companion object {
        val MINIMUM_RELOAD: Duration = Duration.ofSeconds(5)
        val NOT_REQUIRED = ForwardedIdentityClientCertificateSettings(false, null, emptyList(), Duration.ofMinutes(1))
    }
}

/**
 * The trusted authorities of one CA bundle file, reloaded when it changes. A replacement that cannot be read or holds
 * no usable authority is logged and the last good bundle is kept.
 */
internal class ForwardedIdentityClientCertificateTrust(private val path: String, private val clock: Clock) {
    private var authorities: List<X509Certificate> = emptyList()
    private var nextReload: Instant = Instant.MIN
    private var hash: String? = null
    private var generation = 0L
    private val chains = LinkedHashMap<Pair<String, Long>, Pair<Boolean, Instant>>()

    /** Loads the bundle now; true when it holds at least one authority. */
    @Synchronized
    fun load(interval: Duration): Boolean {
        reload(interval)
        return authorities.isNotEmpty()
    }

    /** Whether [certificate] is a trusted client certificate naming one of the allowed DNS names of [settings]. */
    @Synchronized
    fun admit(certificate: X509Certificate, settings: ForwardedIdentityClientCertificateSettings): ForwardedIdentityHopAdmission {
        if (!settings.isConfigured) return ForwardedIdentityHopAdmission.UNTRUSTED_CERTIFICATE
        if (!clock.instant().isBefore(nextReload)) reload(settings.reloadInterval)
        if (authorities.isEmpty() || !buildsTrustedChain(certificate)) return ForwardedIdentityHopAdmission.UNTRUSTED_CERTIFICATE
        val names = dnsNames(certificate)
        return if (settings.allowedDnsNames.any { allowed -> names.any { it.equals(allowed, ignoreCase = true) } }) {
            ForwardedIdentityHopAdmission.AUTHENTICATED
        } else {
            ForwardedIdentityHopAdmission.UNEXPECTED_IDENTITY
        }
    }

    private fun reload(interval: Duration) {
        nextReload = clock.instant().plus(if (interval >= ForwardedIdentityClientCertificateSettings.MINIMUM_RELOAD) interval else ForwardedIdentityClientCertificateSettings.MINIMUM_RELOAD)
        var current: String? = null
        try {
            val bytes = readBounded(Path.of(path))
            current = HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
            if (current == hash) return
            authorities = readAuthorities(bytes)
            hash = current
            generation++
            chains.clear()
        } catch (_: Exception) {
            logger.warn("Forwarded identity trust bundle replacement unavailable at {}, SHA-256 {}; retaining last good bundle", path, current ?: "unavailable")
        }
    }

    private fun buildsTrustedChain(certificate: X509Certificate): Boolean {
        val now = clock.instant()
        if (now.isBefore(certificate.notBefore.toInstant()) || now.isAfter(certificate.notAfter.toInstant())) return false
        val key = fingerprint(certificate) to generation
        chains[key]?.let { (trusted, expires) -> if (now.isBefore(expires)) return trusted }
        val path = try {
            val parameters = PKIXBuilderParameters(authorities.map { TrustAnchor(it, null) }.toSet(), X509CertSelector().apply { this.certificate = certificate })
            parameters.isRevocationEnabled = false
            parameters.date = Date.from(now)
            parameters.addCertStore(CertStore.getInstance("Collection", CollectionCertStoreParameters(authorities + certificate)))
            CertPathBuilder.getInstance("PKIX").build(parameters) as java.security.cert.PKIXCertPathBuilderResult
        } catch (_: Exception) {
            null
        }
        @Suppress("UNCHECKED_CAST")
        val elements = path?.let { (it.certPath.certificates as List<X509Certificate>) + it.trustAnchor.trustedCert }
        val trusted = elements != null && elements.all(::allowsClientAuthentication)
        if (chains.size >= MAX_CACHED_CHAINS) chains.remove(chains.keys.first())
        val expires = if (trusted) elements.minOf { it.notAfter.toInstant() } else now.plusSeconds(5)
        chains[key] = trusted to expires
        return trusted
    }

    companion object {
        private const val MAX_BUNDLE_BYTES = 1024 * 1024
        private const val MAX_CACHED_CHAINS = 64
        private const val CLIENT_AUTHENTICATION = "1.3.6.1.5.5.7.3.2"
        private const val DNS_NAME = 2
        private val logger: Logger = LoggerFactory.getLogger(ForwardedIdentityClientCertificateTrust::class.java)
        private val stores = ConcurrentHashMap<String, ForwardedIdentityClientCertificateTrust>()

        /** The process-wide trust of the bundle at [path]; hosts using the same bundle share it. */
        fun of(path: String?, clock: Clock = Clock.systemUTC()): ForwardedIdentityClientCertificateTrust =
            stores.computeIfAbsent(path.orEmpty()) { ForwardedIdentityClientCertificateTrust(it, clock) }

        fun fingerprint(certificate: X509Certificate): String =
            HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(certificate.encoded))

        private fun readBounded(path: Path): ByteArray {
            if (Files.size(path) > MAX_BUNDLE_BYTES) throw IOException("Forwarded identity CA bundle exceeds 1 MiB.")
            val bytes = Files.readAllBytes(path)
            if (bytes.size > MAX_BUNDLE_BYTES) throw IOException("Forwarded identity CA bundle exceeds 1 MiB.")
            return bytes
        }

        private fun readAuthorities(bytes: ByteArray): List<X509Certificate> {
            val certificates = CertificateFactory.getInstance("X.509").generateCertificates(ByteArrayInputStream(bytes)).map { it as X509Certificate }
            if (certificates.isEmpty() || certificates.any { it.basicConstraints < 0 }) {
                throw IllegalArgumentException("Forwarded identity CA bundle contains no usable authorities.")
            }
            return certificates
        }

        // A certificate without an extended key usage is valid for every purpose; one with it must allow client authentication.
        private fun allowsClientAuthentication(certificate: X509Certificate): Boolean =
            certificate.extendedKeyUsage?.contains(CLIENT_AUTHENTICATION) ?: true

        // The DNS subject alternative names, without wildcards; the common name never counts.
        private fun dnsNames(certificate: X509Certificate): List<String> =
            certificate.subjectAlternativeNames.orEmpty()
                .filter { it.size >= 2 && it[0] == DNS_NAME }
                .mapNotNull { it[1] as? String }
                .filterNot { it.contains('*') }
    }
}

/**
 * Admits the immediate peer of a request as a forwarding hop: with `cratis.arc.forwarded-identity.client-certificate`
 * required, only a TLS connection whose client certificate chains to a configured authority, is valid now, allows client
 * authentication and names an allowed DNS name. Refusals of requests carrying forwarded-identity headers are logged at most
 * once a minute per reason.
 */
internal class ForwardedIdentityHop(
    private val settings: ForwardedIdentityClientCertificateSettings,
    private val clock: Clock = Clock.systemUTC()
) {
    private val warnings = HashMap<ForwardedIdentityHopAdmission, Pair<Instant, Long>>()

    /** Whether admission is required at all. */
    val isRequired: Boolean get() = settings.required

    /** The admission of the immediate peer of [request]. */
    fun admit(request: HttpServletRequest): ForwardedIdentityHopAdmission {
        if (!settings.required) return ForwardedIdentityHopAdmission.NOT_REQUIRED
        if (!request.isSecure) return ForwardedIdentityHopAdmission.NO_TRANSPORT_CERTIFICATE
        val certificate = clientCertificate(request) ?: return ForwardedIdentityHopAdmission.NO_CLIENT_CERTIFICATE
        return ForwardedIdentityClientCertificateTrust.of(settings.trustedCertificateAuthoritiesPath, clock).admit(certificate, settings)
    }

    /** Whether [request] came through an admitted hop; false whenever admission is not required. */
    fun isAdmitted(request: HttpServletRequest): Boolean = admit(request) == ForwardedIdentityHopAdmission.AUTHENTICATED

    /** Logs a refused hop for a request carrying forwarded-identity headers, at most once a minute per [reason]. */
    @Synchronized
    fun report(reason: ForwardedIdentityHopAdmission, request: HttpServletRequest) {
        val now = clock.instant()
        val previous = warnings[reason]
        if (previous != null && Duration.between(previous.first, now) < Duration.ofMinutes(1)) {
            warnings[reason] = previous.first to previous.second + 1
            return
        }
        val certificate = clientCertificate(request)
        logger.warn(
            "Forwarded identity refused: {}; certificate {} ({}); suppressed {}",
            reason,
            certificate?.let(ForwardedIdentityClientCertificateTrust::fingerprint) ?: "none",
            certificate?.subjectX500Principal?.name ?: "none",
            previous?.second ?: 0L
        )
        warnings[reason] = now to 0L
    }

    /** Fails startup when admission is required but not configured, or its bundle cannot be loaded. */
    fun validate() {
        if (!settings.required) return
        check(settings.isConfigured) {
            "cratis.arc.forwarded-identity.client-certificate requires trusted-certificate-authorities-path, allowed-dns-names " +
                "without wildcards, and a reload-interval of at least 5 seconds."
        }
        check(ForwardedIdentityClientCertificateTrust.of(settings.trustedCertificateAuthoritiesPath, clock).load(settings.reloadInterval)) {
            "cratis.arc.forwarded-identity.client-certificate.trusted-certificate-authorities-path is unavailable or holds no usable authority."
        }
        logger.warn(
            "Forwarded identity requires a transport client certificate. Configure the servlet container to request client " +
                "certificates (server.ssl.client-auth=want or need). Arc does not change TLS settings. Without a trusted transport " +
                "certificate, forwarded identity is refused."
        )
    }

    private companion object {
        const val CLIENT_CERTIFICATE_ATTRIBUTE = "jakarta.servlet.request.X509Certificate"
        val logger: Logger = LoggerFactory.getLogger(ForwardedIdentityHop::class.java)

        fun clientCertificate(request: HttpServletRequest): X509Certificate? =
            (request.getAttribute(CLIENT_CERTIFICATE_ATTRIBUTE) as? Array<*>)?.firstOrNull() as? X509Certificate
    }
}
