// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.cert.X509Certificate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.mock.web.MockHttpServletRequest

class ArcForwardedIdentityHopTests {
    private fun settings(path: String? = TestCertificates.authorities.toString(), names: List<String> = listOf("proxy.test")) =
        ForwardedIdentityClientCertificateSettings(true, path, names, Duration.ofMinutes(1))

    private fun request(certificate: X509Certificate?, secure: Boolean = true) = MockHttpServletRequest().also { request ->
        request.isSecure = secure
        certificate?.let { request.setAttribute("jakarta.servlet.request.X509Certificate", arrayOf(it)) }
    }

    private fun admit(certificate: X509Certificate?, secure: Boolean = true, names: List<String> = listOf("proxy.test")) =
        ForwardedIdentityHop(settings(names = names)).admit(request(certificate, secure))

    @Test
    fun `a trusted client certificate naming an allowed DNS name is an admitted hop`() {
        assertEquals(ForwardedIdentityHopAdmission.AUTHENTICATED, admit(TestCertificates.proxy))
        assertEquals(ForwardedIdentityHopAdmission.AUTHENTICATED, admit(TestCertificates.proxy, names = listOf("PROXY.test")))
    }

    @Test
    fun `plain HTTP, a missing certificate, an untrusted, expired or server-only certificate and another name are refused`() {
        assertEquals(ForwardedIdentityHopAdmission.NO_TRANSPORT_CERTIFICATE, admit(TestCertificates.proxy, secure = false))
        assertEquals(ForwardedIdentityHopAdmission.NO_CLIENT_CERTIFICATE, admit(null))
        assertEquals(ForwardedIdentityHopAdmission.UNTRUSTED_CERTIFICATE, admit(TestCertificates.untrusted))
        assertEquals(ForwardedIdentityHopAdmission.UNTRUSTED_CERTIFICATE, admit(TestCertificates.expired))
        assertEquals(ForwardedIdentityHopAdmission.UNTRUSTED_CERTIFICATE, admit(TestCertificates.serverOnly))
        assertEquals(ForwardedIdentityHopAdmission.UNEXPECTED_IDENTITY, admit(TestCertificates.other))
    }

    @Test
    fun `admission that is not required admits nothing and refuses nothing`() {
        val hop = ForwardedIdentityHop(ForwardedIdentityClientCertificateSettings.NOT_REQUIRED)
        assertEquals(ForwardedIdentityHopAdmission.NOT_REQUIRED, hop.admit(request(null, secure = false)))
        assertFalse(hop.isAdmitted(request(TestCertificates.proxy)))
    }

    @Test
    fun `a replaced bundle is picked up after the reload interval and an unreadable one keeps the last good bundle`() {
        val bundle = Files.createTempFile("arc-hop", ".pem")
        Files.copy(TestCertificates.authorities, bundle, StandardCopyOption.REPLACE_EXISTING)
        val clock = MovableClock(Instant.now())
        val trust = ForwardedIdentityClientCertificateTrust(bundle.toString(), clock)
        val settings = settings(bundle.toString())
        assertEquals(ForwardedIdentityHopAdmission.AUTHENTICATED, trust.admit(TestCertificates.proxy, settings))

        Files.copy(TestCertificates.otherAuthorities, bundle, StandardCopyOption.REPLACE_EXISTING)
        assertEquals(ForwardedIdentityHopAdmission.AUTHENTICATED, trust.admit(TestCertificates.proxy, settings))
        clock.advance(Duration.ofMinutes(1))
        assertEquals(ForwardedIdentityHopAdmission.UNTRUSTED_CERTIFICATE, trust.admit(TestCertificates.proxy, settings))

        Files.writeString(bundle, "not a certificate")
        clock.advance(Duration.ofMinutes(1))
        assertEquals(ForwardedIdentityHopAdmission.AUTHENTICATED, trust.admit(TestCertificates.untrusted, settings))
    }

    @Test
    fun `required admission fails startup without a bundle, a DNS allowlist or with a wildcard, and with an unusable bundle`() {
        fun failure(settings: ForwardedIdentityClientCertificateSettings) = assertThrows<IllegalStateException> { ForwardedIdentityHop(settings).validate() }.message!!
        assertTrue(failure(settings(path = null)).contains("trusted-certificate-authorities-path"))
        assertTrue(failure(settings(names = emptyList())).contains("allowed-dns-names"))
        assertTrue(failure(settings(names = listOf("*.test"))).contains("allowed-dns-names"))
        val leafOnly = Files.createTempFile("arc-hop-leaf", ".pem")
        Files.copy(TestCertificates.directory.resolve("proxy.pem"), leafOnly, StandardCopyOption.REPLACE_EXISTING)
        assertTrue(failure(settings(path = leafOnly.toString())).contains("no usable authority"))
        ForwardedIdentityHop(settings()).validate()
    }

    private class MovableClock(private var now: Instant) : Clock() {
        fun advance(duration: Duration) {
            now = now.plus(duration)
        }

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId?): Clock = this

        override fun instant(): Instant = now
    }
}
