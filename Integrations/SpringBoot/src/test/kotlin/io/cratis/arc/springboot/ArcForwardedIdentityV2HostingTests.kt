// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.artifacts.ArcArtifactModule
import io.cratis.arc.identity.IdentityDetails
import io.cratis.arc.identity.IdentityDetailsProvider
import io.cratis.arc.identity.IdentityProviderContext
import io.cratis.arc.rehearsals.RehearsalDefinition
import io.cratis.arc.rehearsals.RehearsalHeaders
import io.cratis.arc.rehearsals.rehearsal
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.time.Duration
import java.time.Instant
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import tools.jackson.databind.ObjectMapper

/**
 * Signed forwarded identity v2 on a running TLS host that requests client certificates: the forwarding hop presents its
 * client certificate, and the envelope, the browser session and the nonce are verified as Arc on .NET verifies them.
 */
@SpringBootTest(
    classes = [ArcForwardedIdentityV2HostingTests.Application::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "cratis.arc.forwarded-identity.v2.enabled=true",
        "cratis.arc.forwarded-identity.v2.audience=${ForwardedIdentityV2Signer.AUDIENCE}",
        "cratis.arc.forwarded-identity.v2.realm-issuer=${ForwardedIdentityV2Signer.REALM_ISSUER}",
        "cratis.arc.forwarded-identity.v2.process-local-nonce-store=true",
        "cratis.arc.forwarded-identity.client-certificate.required=true",
        "cratis.arc.forwarded-identity.client-certificate.allowed-dns-names[0]=proxy.test",
        "server.ssl.enabled=true",
        "server.ssl.key-store-type=PKCS12",
        "server.ssl.key-store-password=${TestCertificates.PASSWORD}",
        "server.ssl.key-alias=server",
        "server.ssl.client-auth=want",
        "server.ssl.trust-store-type=PKCS12",
        "server.ssl.trust-store-password=${TestCertificates.PASSWORD}"
    ]
)
internal class ArcForwardedIdentityV2HostingTests {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var objectMapper: ObjectMapper

    private fun client(keyStore: Path?): HttpClient {
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(load(TestCertificates.serverTrustStore)) }
        val keys = keyStore?.let { KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(load(it), TestCertificates.PASSWORD.toCharArray()) } }
        val context = SSLContext.getInstance("TLS").apply { init(keys?.keyManagers, trust.trustManagers, null) }
        return HttpClient.newBuilder().sslContext(context).version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build()
    }

    private fun load(path: Path): KeyStore = KeyStore.getInstance("PKCS12").apply {
        Files.newInputStream(path).use { load(it, TestCertificates.PASSWORD.toCharArray()) }
    }

    private fun send(
        method: String,
        path: String,
        headers: Map<String, String>,
        envelope: String?,
        keyStore: Path? = TestCertificates.proxyKeyStore,
        extra: Map<String, String> = emptyMap()
    ): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create("https://localhost:$port$path"))
            .method(method, if (method == "POST") HttpRequest.BodyPublishers.ofString("""{"value":"hello"}""") else HttpRequest.BodyPublishers.noBody())
            .header("Content-Type", "application/json")
            .timeout(Duration.ofSeconds(10))
        (headers + extra).forEach(request::header)
        envelope?.let { request.header(ForwardedIdentityV2Headers.SIGNATURE_HEADER, it) }
        return client(keyStore).send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun signed(method: String, path: String, headers: Map<String, String>): String =
        ForwardedIdentityV2Signer.envelope(method, path, headers, Instant.now().epochSecond)

    @Test
    fun `a v2 browser session from the admitted hop is the persisted person, once`() {
        val headers = ForwardedIdentityV2Signer.browserSession(Instant.now().epochSecond)
        val envelope = signed("GET", "/.cratis/me", headers)
        val response = send("GET", "/.cratis/me", headers, envelope)
        assertEquals(200, response.statusCode(), response.body())
        val details = objectMapper.readTree(response.body()).path("details")
        assertEquals("person-1", details.path("name").asString())
        assertEquals("BrowserSession|credential-test|example:read,example:write", details.path("caller").asString())
        assertEquals(401, send("GET", "/.cratis/me", headers, envelope).statusCode(), "a replayed nonce is refused")
    }

    @Test
    fun `without the hop's client certificate, from another hop, unsigned or tampered there is no identity`() {
        val headers = ForwardedIdentityV2Signer.browserSession(Instant.now().epochSecond)
        assertEquals(401, send("GET", "/.cratis/me", headers, signed("GET", "/.cratis/me", headers), keyStore = null).statusCode())
        assertEquals(401, send("GET", "/.cratis/me", headers, signed("GET", "/.cratis/me", headers), keyStore = TestCertificates.otherKeyStore).statusCode())
        assertEquals(401, send("GET", "/.cratis/me", headers, null).statusCode())
        val tampered = signed("GET", "/.cratis/me", headers)
        assertEquals(401, send("GET", "/.cratis/me", headers + ("x-cratis-acr" to "elevated"), tampered).statusCode())
    }

    @Test
    fun `an account the person directory does not know gets no identity`() {
        val unknown = "0c3d6a4e-5f61-4a7b-8c9d-0e1f2a3b4c5d"
        val principal = java.util.Base64.getEncoder().encodeToString(
            """{"userId":"$unknown","userDetails":"Someone","userRoles":[],"claims":[]}""".toByteArray()
        )
        val headers = ForwardedIdentityV2Signer.browserSession(Instant.now().epochSecond) +
            mapOf("x-ms-client-principal" to principal, "x-ms-client-principal-id" to unknown, "x-cratis-subject" to unknown)
        assertEquals(401, send("GET", "/.cratis/me", headers, signed("GET", "/.cratis/me", headers)).statusCode())
    }

    @Test
    fun `a rehearsal is not covered by v2, so the switching policy decides it as Arc on dotnet does`() {
        val headers = ForwardedIdentityV2Signer.browserSession(Instant.now().epochSecond)
        val response = send("POST", COMMAND_ROUTE, headers, signed("POST", COMMAND_ROUTE, headers), extra = mapOf(RehearsalHeaders.REHEARSAL to "Staging"))
        assertEquals(403, response.statusCode(), response.body())
        assertEquals("switching-not-allowed", objectMapper.readTree(response.body()).path("refusal").asString())
        assertEquals(200, send("POST", COMMAND_ROUTE, headers, signed("POST", COMMAND_ROUTE, headers)).statusCode())
    }

    @Test
    fun `a v1 envelope is refused by a v2-only host`() {
        val envelope = ForwardedIdentitySigner.envelope("v1", "GET", "/.cratis/me", ForwardedIdentitySigner.BASE_HEADERS, Instant.now().epochSecond, ForwardedIdentitySigner.nonce())
        assertEquals(401, send("GET", "/.cratis/me", ForwardedIdentitySigner.BASE_HEADERS, envelope).statusCode())
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = [ServletWebSecurityAutoConfiguration::class, UserDetailsServiceAutoConfiguration::class])
    class Application {
        @Bean
        fun javaFixtureModule(): ArcArtifactModule = JavaFixtureArcArtifactModule()

        @Bean
        fun staging(): RehearsalDefinition = rehearsal("Staging")

        @Bean
        fun persons(): ForwardedCallerPersonDirectory = ForwardedCallerPersonDirectory { issuer, subject ->
            if (issuer == ForwardedIdentityV2Signer.REALM_ISSUER && subject == ForwardedIdentityV2Signer.SUBJECT) "person-1" else null
        }

        @Bean
        fun identityDetailsProvider(): IdentityDetailsProvider<Details> = object : IdentityDetailsProvider<Details> {
            override val detailsType: Class<Details> = Details::class.java
            override suspend fun provide(context: IdentityProviderContext): IdentityDetails<Details> {
                fun claims(type: String) = context.claims.filter { it.type == type }.map { it.value }
                val caller = listOf(
                    claims(ForwardedIdentityV2Authentication.CREDENTIAL_KIND_CLAIM).joinToString(","),
                    claims(ForwardedIdentityV2Authentication.CREDENTIAL_ID_CLAIM).joinToString(","),
                    claims(ForwardedIdentityV2Authentication.SCOPE_CLAIM).joinToString(",")
                ).joinToString("|")
                return IdentityDetails(true, Details(context.name, caller))
            }
        }
    }

    data class Details(val name: String, val caller: String)

    private companion object {
        const val COMMAND_ROUTE = "/api/fixtures/java-fixture-command"

        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            registry.add("server.ssl.key-store") { "file:${TestCertificates.serverKeyStore}" }
            registry.add("server.ssl.trust-store") { "file:${TestCertificates.authorityTrustStore}" }
            registry.add("cratis.arc.forwarded-identity.client-certificate.trusted-certificate-authorities-path") { TestCertificates.authorities.toString() }
            // An indexed list binds from one property source, so both fields of the key come from here.
            registry.add("cratis.arc.forwarded-identity.v2.keys[0].key-id") { ForwardedIdentityV2Signer.KEY_ID }
            registry.add("cratis.arc.forwarded-identity.v2.keys[0].public-key-pem") { ForwardedIdentityV2Signer.publicKeyPem }
        }
    }
}
