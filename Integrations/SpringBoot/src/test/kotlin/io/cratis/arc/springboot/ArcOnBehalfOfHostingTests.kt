// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.artifacts.ArcArtifactModule
import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.availability.AvailabilityDefinition
import io.cratis.arc.availability.AvailabilityExpression
import io.cratis.arc.availability.AvailabilityOptions
import io.cratis.arc.availability.InMemoryAvailability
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
import java.time.Duration
import java.time.Instant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.runner.WebApplicationContextRunner
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource

/**
 * Proves on-behalf forwarding end to end on a real servlet host: the published forwarded-identity envelope wraps an
 * RS256 on-behalf assertion, the represented user becomes the principal with the support person as its actor, the
 * session runs in the rehearsal it is pinned to without overrides, and anything that does not verify gets no identity.
 */
@SpringBootTest(
    classes = [ArcOnBehalfOfHostingTests.Application::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "cratis.arc.forwarded-identity.enabled=true",
        "cratis.arc.forwarded-identity.audience=arc-test",
        "cratis.arc.forwarded-identity.keys[0].key-id=k1",
        "cratis.arc.forwarded-identity.keys[0].secret-base64=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=",
        "cratis.arc.on-behalf-of.enabled=true",
        "cratis.arc.on-behalf-of.issuer=${OnBehalfOfSigner.ISSUER}",
        "cratis.arc.on-behalf-of.audience=${OnBehalfOfSigner.AUDIENCE}"
    ]
)
internal class ArcOnBehalfOfHostingTests {
    @LocalServerPort
    var port: Int = 0

    private val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build()

    private fun send(version: String, signed: Map<String, String>, method: String = "POST", path: String = COMMAND_ROUTE): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
            .method(method, if (method == "POST") HttpRequest.BodyPublishers.ofString("""{"value":"hello"}""") else HttpRequest.BodyPublishers.noBody())
            .header("Content-Type", "application/json")
            .timeout(Duration.ofSeconds(10))
        signed.forEach(request::header)
        val envelope = ForwardedIdentitySigner.envelope(version, method, path, signed, Instant.now().epochSecond, ForwardedIdentitySigner.nonce())
        request.header(FORWARDED_IDENTITY_SIGNATURE_HEADER, envelope)
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    @Test
    fun `a verified on-behalf forward makes the represented user the principal with the actor acting on its behalf`() {
        val response = send("v3", pinned(OnBehalfOfSigner.headers(claims = mapOf("htm" to "POST", "htu" to COMMAND_ROUTE))))
        assertEquals(200, response.statusCode(), response.body())

        val filter = ArcForwardedIdentityFilter(
            forwardedIdentityVerifier(forwardedIdentityProperties(), null),
            OnBehalfOfVerifier.from(onBehalfOfProperties())
        )
        val principal = filtered(filter, OnBehalfOfSigner.headers()).getAttribute(ArcAuthenticationAttributes.PRINCIPAL) as ArcPrincipal
        assertEquals("u", principal.id)
        assertEquals("n", principal.name)
        assertEquals("support-7", principal.actor?.id)
        assertEquals("Sam Support", principal.actor?.name)
        assertFalse(principal.isInRole("Admin"), "The actor's roles never authorize the request")
    }

    @Test
    fun `an on-behalf session runs in its pinned rehearsal without availability overrides`() {
        assertEquals(200, send("v3", pinned(OnBehalfOfSigner.headers())).statusCode())
        assertEquals(403, send("v3", OnBehalfOfSigner.headers()).statusCode(), "Outside the pinned rehearsal the command is unavailable")
    }

    @Test
    fun `a forward that does not verify gets no identity`() {
        val replayed = OnBehalfOfSigner.headers()
        assertEquals(200, me(replayed).statusCode())
        assertEquals(401, me(replayed).statusCode(), "An assertion is accepted once")

        assertEquals(401, me(OnBehalfOfSigner.headers(keyPair = OnBehalfOfSigner.otherKeys)).statusCode())

        val selfActing = OnBehalfOfSigner.base64("""{"userId":"u","userDetails":"n"}""")
        assertEquals(401, me(OnBehalfOfSigner.headers(actor = selfActing, claims = mapOf("act" to mapOf("sub" to "u")))).statusCode())
        assertEquals(401, me(OnBehalfOfSigner.headers() - ON_BEHALF_ASSERTION_HEADER).statusCode())
        assertEquals(401, me(OnBehalfOfSigner.headers(claims = mapOf("htm" to "POST"))).statusCode(), "Bound to another method")
    }

    @Test
    fun `an on-behalf forward for one tenant gets no identity in another`() {
        val filter = ArcForwardedIdentityFilter(
            forwardedIdentityVerifier(forwardedIdentityProperties(), null),
            OnBehalfOfVerifier.from(onBehalfOfProperties()),
            "x-cratis-tenant-id"
        )
        val forTenantA = OnBehalfOfSigner.headers(claims = mapOf("tenant" to "tenant-a"))

        assertNull(filtered(filter, forTenantA, "tenant-b").getAttribute(ArcAuthenticationAttributes.PRINCIPAL))
        val inTenantA = filtered(filter, OnBehalfOfSigner.headers(claims = mapOf("tenant" to "tenant-a")), "tenant-a")
        assertEquals("support-7", (inTenantA.getAttribute(ArcAuthenticationAttributes.PRINCIPAL) as ArcPrincipal).actor?.id)
    }

    @Test
    fun `with client-certificate admission required, forwards are accepted only from an admitted hop`() {
        val hop = ForwardedIdentityHop(
            ForwardedIdentityClientCertificateSettings(true, TestCertificates.authorities.toString(), listOf("proxy.test"), java.time.Duration.ofMinutes(1))
        )
        fun filter() = ArcForwardedIdentityFilter(
            forwardedIdentityVerifier(forwardedIdentityProperties(), null),
            OnBehalfOfVerifier.from(onBehalfOfProperties()),
            hop = hop
        )
        fun principal(headers: Map<String, String>, certificate: java.security.cert.X509Certificate?) =
            filtered(filter(), headers) { request ->
                request.isSecure = true
                certificate?.let { request.setAttribute("jakarta.servlet.request.X509Certificate", arrayOf(it)) }
            }.getAttribute(ArcAuthenticationAttributes.PRINCIPAL) as ArcPrincipal?

        assertNull(principal(OnBehalfOfSigner.headers(), null))
        assertNull(principal(OnBehalfOfSigner.headers(), TestCertificates.other))
        assertNull(principal(ForwardedIdentitySigner.BASE_HEADERS, TestCertificates.untrusted))
        assertEquals("support-7", principal(OnBehalfOfSigner.headers(), TestCertificates.proxy)?.actor?.id)
        assertEquals("u", principal(ForwardedIdentitySigner.BASE_HEADERS, TestCertificates.proxy)?.id)
    }

    @Test
    fun `without on-behalf forwarding enabled an on-behalf forward gets no identity`() {
        val filter = ArcForwardedIdentityFilter(forwardedIdentityVerifier(forwardedIdentityProperties(), null))

        assertNull(filtered(filter, OnBehalfOfSigner.headers()).getAttribute(ArcAuthenticationAttributes.PRINCIPAL))
    }

    @Test
    fun `a misconfigured on-behalf forwarding fails startup`() {
        WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ArcAutoConfiguration::class.java, ArcWebAutoConfiguration::class.java))
            .withPropertyValues(
                "cratis.arc.forwarded-identity.enabled=true",
                "cratis.arc.forwarded-identity.audience=arc-test",
                "cratis.arc.forwarded-identity.keys[0].key-id=k1",
                "cratis.arc.forwarded-identity.keys[0].secret-base64=${ForwardedIdentitySigner.KEY_BASE64}",
                "cratis.arc.on-behalf-of.enabled=true",
                "cratis.arc.on-behalf-of.issuer=${OnBehalfOfSigner.ISSUER}"
            )
            .run { context ->
                assertThat(context).hasFailed()
                assertThat(context.startupFailure).hasStackTraceContaining("an issuer and an audience are required")
            }
    }

    private fun me(headers: Map<String, String>) = send("v1", headers, "GET", "/.cratis/me")

    private fun filtered(
        filter: ArcForwardedIdentityFilter,
        headers: Map<String, String>,
        tenant: String? = null,
        transport: (org.springframework.mock.web.MockHttpServletRequest) -> Unit = {}
    ): org.springframework.mock.web.MockHttpServletRequest {
        val request = org.springframework.mock.web.MockHttpServletRequest("POST", COMMAND_ROUTE).also(transport)
        // AuthProxy signs the tenant header with the identity, so a mismatch is the assertion's, not the envelope's.
        val signed = headers + (tenant?.let { mapOf("x-cratis-tenant-id" to it) } ?: emptyMap())
        signed.forEach(request::addHeader)
        request.addHeader(
            FORWARDED_IDENTITY_SIGNATURE_HEADER,
            ForwardedIdentitySigner.envelope("v1", "POST", COMMAND_ROUTE, signed, Instant.now().epochSecond, ForwardedIdentitySigner.nonce())
        )
        filter.doFilter(request, org.springframework.mock.web.MockHttpServletResponse()) { _, _ -> }
        return request
    }

    private fun onBehalfOfProperties() = ArcOnBehalfOfProperties().apply {
        isEnabled = true
        issuer = OnBehalfOfSigner.ISSUER
        audience = OnBehalfOfSigner.AUDIENCE
        signingKeys = listOf(ArcOnBehalfOfProperties.SigningKey().apply {
            keyId = OnBehalfOfSigner.KEY_ID
            publicKeyPem = OnBehalfOfSigner.PUBLIC_KEY_PEM
        })
    }

    private fun pinned(headers: Map<String, String>) =
        headers + (RehearsalHeaders.REHEARSAL to "Staging") + (RehearsalHeaders.AVAILABILITY_OVERRIDE_PERMISSION to "none")

    private fun forwardedIdentityProperties() = ArcForwardedIdentityProperties().apply {
        audience = ForwardedIdentitySigner.AUDIENCE
        keys = listOf(ArcForwardedIdentityProperties.Key().apply { keyId = "k1"; secretBase64 = ForwardedIdentitySigner.KEY_BASE64 })
    }

    data class Details(val name: String)

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = [ServletWebSecurityAutoConfiguration::class, UserDetailsServiceAutoConfiguration::class])
    class Application {
        @Bean
        fun javaFixtureModule(): ArcArtifactModule = JavaFixtureArcArtifactModule()

        @Bean
        fun identityDetailsProvider(): IdentityDetailsProvider<Details> = object : IdentityDetailsProvider<Details> {
            override val detailsType: Class<Details> = Details::class.java
            override suspend fun provide(context: IdentityProviderContext): IdentityDetails<Details> =
                IdentityDetails(true, Details(context.name))
        }

        @Bean
        fun memory(): InMemoryAvailability = InMemoryAvailability()

        @Bean
        fun availability(memory: InMemoryAvailability): AvailabilityOptions = AvailabilityOptions(
            AvailabilityDefinition(parts = mapOf(COMMAND to listOf(AvailabilityExpression.availableFor("Plus")))),
            memory,
            memory
        )

        @Bean
        fun staging(): RehearsalDefinition = rehearsal("Staging") { grants("Plus") }
    }

    companion object {
        /** The public key is generated per run, so it is supplied the way an application's secret provider would. */
        @JvmStatic
        @DynamicPropertySource
        fun publicKey(registry: DynamicPropertyRegistry) {
            // A list binds from one property source, so the whole key is supplied here.
            registry.add("cratis.arc.on-behalf-of.signing-keys[0].key-id") { OnBehalfOfSigner.KEY_ID }
            registry.add("cratis.arc.on-behalf-of.signing-keys[0].public-key-pem") { OnBehalfOfSigner.PUBLIC_KEY_PEM }
        }

        private const val COMMAND = "io.cratis.arc.springboot.JavaFixtureArcArtifactModule\$JavaFixtureCommand"
        private const val COMMAND_ROUTE = "/api/fixtures/java-fixture-command"
    }
}
