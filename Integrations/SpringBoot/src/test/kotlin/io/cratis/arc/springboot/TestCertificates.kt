// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit

/**
 * TEST-ONLY certificates, generated once per test JVM with the JDK's `keytool` into a temporary directory, so no key
 * material is committed: a test CA, client certificates it issues for the forwarding hop (`proxy.test`, client
 * authentication), and the variations the hop admission refuses.
 */
internal object TestCertificates {
    const val PASSWORD = "changeit"

    val directory: Path by lazy { Files.createTempDirectory("arc-hop-certificates").also(::generate) }

    /** The PEM bundle holding the test CA. */
    val authorities: Path get() = directory.resolve("ca.pem")

    /** The PEM bundle holding an unrelated CA. */
    val otherAuthorities: Path get() = directory.resolve("other-ca.pem")

    /** A PKCS12 key store with the hop's key and its certificate chain, for a TLS client. */
    val proxyKeyStore: Path get() = directory.resolve("proxy.p12")

    /** A PKCS12 key store with a client certificate for another DNS name, issued by the test CA. */
    val otherKeyStore: Path get() = directory.resolve("other.p12")

    /** A PKCS12 key store with the server's self-signed `localhost` certificate. */
    val serverKeyStore: Path get() = directory.resolve("server.p12")

    /** A PKCS12 trust store holding the server certificate, for a TLS client. */
    val serverTrustStore: Path get() = directory.resolve("server-trust.p12")

    /** A PKCS12 trust store holding the test CA, for the server. */
    val authorityTrustStore: Path get() = directory.resolve("ca-trust.p12")

    fun certificate(name: String): X509Certificate =
        Files.newInputStream(directory.resolve("$name.pem")).use { CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate }

    /** The trusted client certificate for `proxy.test`. */
    val proxy: X509Certificate get() = certificate("proxy")

    /** A trusted client certificate for `other.test`. */
    val other: X509Certificate get() = certificate("other")

    /** A certificate for `proxy.test` issued by the test CA for server authentication only. */
    val serverOnly: X509Certificate get() = certificate("server-only")

    /** A certificate for `proxy.test` issued by the test CA that is no longer valid. */
    val expired: X509Certificate get() = certificate("expired")

    /** A certificate for `proxy.test` issued by an unrelated CA. */
    val untrusted: X509Certificate get() = certificate("untrusted")

    private fun generate(directory: Path) {
        fun keytool(vararg arguments: String) {
            val command = listOf(File(System.getProperty("java.home"), "bin/keytool").path) + arguments
            val process = ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { "keytool ${arguments.first()} failed: $output" }
        }
        fun keyPair(store: String, alias: String, name: String, vararg extensions: String) = keytool(
            "-genkeypair", "-alias", alias, "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=$name", "-validity", "3650",
            "-keystore", store, "-storetype", "PKCS12", "-storepass", PASSWORD, "-keypass", PASSWORD, *extensions
        )
        fun export(store: String, alias: String, file: String) =
            keytool("-exportcert", "-rfc", "-alias", alias, "-keystore", store, "-storepass", PASSWORD, "-file", file)
        fun issue(ca: String, name: String, store: String, vararg extensions: String) {
            keyPair(store, "leaf", name)
            keytool("-certreq", "-alias", "leaf", "-keystore", store, "-storepass", PASSWORD, "-file", "$name.csr")
            keytool(
                "-gencert", "-rfc", "-alias", "ca", "-keystore", ca, "-storepass", PASSWORD, "-infile", "$name.csr", "-outfile", "$name.pem",
                *extensions
            )
        }

        keyPair("ca.p12", "ca", "Arc Test CA", "-ext", "bc:c")
        export("ca.p12", "ca", "ca.pem")
        keyPair("other-ca.p12", "ca", "Other Test CA", "-ext", "bc:c")
        export("other-ca.p12", "ca", "other-ca.pem")

        issue("ca.p12", "proxy", "proxy.p12", "-ext", "san=dns:proxy.test", "-ext", "eku=clientAuth", "-validity", "3650")
        keytool("-importcert", "-noprompt", "-alias", "ca", "-file", "ca.pem", "-keystore", "proxy.p12", "-storepass", PASSWORD)
        keytool("-importcert", "-alias", "leaf", "-file", "proxy.pem", "-keystore", "proxy.p12", "-storepass", PASSWORD)

        issue("ca.p12", "other", "other.p12", "-ext", "san=dns:other.test", "-ext", "eku=clientAuth", "-validity", "3650")
        keytool("-importcert", "-noprompt", "-alias", "ca", "-file", "ca.pem", "-keystore", "other.p12", "-storepass", PASSWORD)
        keytool("-importcert", "-alias", "leaf", "-file", "other.pem", "-keystore", "other.p12", "-storepass", PASSWORD)

        issue("ca.p12", "server-only", "server-only.p12", "-ext", "san=dns:proxy.test", "-ext", "eku=serverAuth", "-validity", "3650")
        issue("ca.p12", "expired", "expired.p12", "-ext", "san=dns:proxy.test", "-ext", "eku=clientAuth", "-startdate", "-3d", "-validity", "1")
        issue("other-ca.p12", "untrusted", "untrusted.p12", "-ext", "san=dns:proxy.test", "-ext", "eku=clientAuth", "-validity", "3650")

        keyPair("server.p12", "server", "localhost", "-ext", "san=dns:localhost,ip:127.0.0.1")
        export("server.p12", "server", "server.pem")
        keytool("-importcert", "-noprompt", "-alias", "server", "-file", "server.pem", "-keystore", "server-trust.p12", "-storetype", "PKCS12", "-storepass", PASSWORD)
        keytool("-importcert", "-noprompt", "-alias", "ca", "-file", "ca.pem", "-keystore", "ca-trust.p12", "-storetype", "PKCS12", "-storepass", PASSWORD)
    }
}
