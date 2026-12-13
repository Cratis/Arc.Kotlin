// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.artifacts.ArcArtifactModule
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
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.runner.WebApplicationContextRunner
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import tools.jackson.databind.ObjectMapper

@SpringBootTest(
    classes = [ArcForwardedIdentityHostingTests.Application::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "cratis.arc.forwarded-identity.enabled=true",
        "cratis.arc.forwarded-identity.audience=arc-test",
        "cratis.arc.forwarded-identity.keys[0].key-id=k1",
        "cratis.arc.forwarded-identity.keys[0].secret-base64=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="
    ]
)
internal class ArcForwardedIdentityHostingTests {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var objectMapper: ObjectMapper

    private val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build()

    private fun send(method: String, path: String, version: String?, signed: Map<String, String>, extra: Map<String, String> = emptyMap()): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
            .method(method, if (method == "POST") HttpRequest.BodyPublishers.ofString("""{"value":"hello"}""") else HttpRequest.BodyPublishers.noBody())
            .header("Content-Type", "application/json")
            .timeout(Duration.ofSeconds(10))
        (signed + extra).forEach(request::header)
        version?.let {
            val envelope = ForwardedIdentitySigner.envelope(it, method, path, signed, Instant.now().epochSecond, ForwardedIdentitySigner.nonce())
            request.header(FORWARDED_IDENTITY_SIGNATURE_HEADER, envelope)
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun refusal(response: HttpResponse<String>): String {
        assertEquals(403, response.statusCode(), response.body())
        return objectMapper.readTree(response.body()).path("refusal").asString()
    }

    @Test
    fun `a v1 proof establishes the identity`() {
        val response = send("GET", "/.cratis/me", "v1", ForwardedIdentitySigner.BASE_HEADERS)
        assertEquals(200, response.statusCode(), response.body())
        assertEquals("n", objectMapper.readTree(response.body()).path("details").path("name").asString())
        assertEquals(401, send("GET", "/.cratis/me", null, ForwardedIdentitySigner.BASE_HEADERS).statusCode())
    }

    @Test
    fun `a rehearsal is trusted only under a v3 proof`() {
        val inStaging = ForwardedIdentitySigner.BASE_HEADERS + (RehearsalHeaders.REHEARSAL to "Staging") +
            (RehearsalHeaders.AVAILABILITY_OVERRIDE_PERMISSION to "none")
        assertEquals(200, send("POST", COMMAND_ROUTE, "v3", inStaging).statusCode())
        assertEquals(403, send("POST", COMMAND_ROUTE, "v3", ForwardedIdentitySigner.BASE_HEADERS).statusCode())
        assertEquals("not-proven", refusal(send("POST", COMMAND_ROUTE, "v1", ForwardedIdentitySigner.BASE_HEADERS, mapOf(RehearsalHeaders.REHEARSAL to "Staging"))))
        assertEquals("not-proven", refusal(send("POST", COMMAND_ROUTE, null, inStaging)))
    }

    @Test
    fun `signed forwarded identity and the unsigned platform bridge cannot both be on`() {
        WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ArcAutoConfiguration::class.java, ArcWebAutoConfiguration::class.java))
            .withPropertyValues(
                "cratis.arc.forwarded-identity.enabled=true",
                "cratis.arc.forwarded-identity.audience=arc-test",
                "cratis.arc.forwarded-identity.keys[0].key-id=k1",
                "cratis.arc.forwarded-identity.keys[0].secret-base64=${ForwardedIdentitySigner.KEY_BASE64}",
                "cratis.arc.platform-identity.enabled=true"
            )
            .run { context ->
                assertThat(context).hasFailed()
                assertThat(context.startupFailure).hasStackTraceContaining("cannot both be on")
            }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = [ServletWebSecurityAutoConfiguration::class, UserDetailsServiceAutoConfiguration::class])
    class Application {
        @Bean
        fun javaFixtureModule(): ArcArtifactModule = JavaFixtureArcArtifactModule()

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

        @Bean
        fun identityDetailsProvider(): IdentityDetailsProvider<Details> = object : IdentityDetailsProvider<Details> {
            override val detailsType: Class<Details> = Details::class.java
            override suspend fun provide(context: IdentityProviderContext): IdentityDetails<Details> =
                IdentityDetails(true, Details(context.name))
        }
    }

    data class Details(val name: String)

    private companion object {
        const val COMMAND = "io.cratis.arc.springboot.JavaFixtureArcArtifactModule\$JavaFixtureCommand"
        const val COMMAND_ROUTE = "/api/fixtures/java-fixture-command"
    }
}
