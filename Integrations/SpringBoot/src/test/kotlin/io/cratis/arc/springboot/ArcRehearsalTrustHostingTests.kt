// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.artifacts.ArcArtifactModule
import io.cratis.arc.availability.AvailabilityDefinition
import io.cratis.arc.availability.AvailabilityExpression
import io.cratis.arc.availability.AvailabilityOptions
import io.cratis.arc.availability.AvailabilityOverrideEncoding
import io.cratis.arc.availability.AvailabilityService
import io.cratis.arc.availability.AvailabilitySwitch
import io.cratis.arc.availability.InMemoryAvailability
import io.cratis.arc.rehearsals.ForwardedRehearsalProof
import io.cratis.arc.rehearsals.RehearsalDefinition
import io.cratis.arc.rehearsals.RehearsalHeaders
import io.cratis.arc.rehearsals.rehearsal
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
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
import org.springframework.test.context.ActiveProfiles

private const val GATED_COMMAND = "io.cratis.arc.springboot.JavaFixtureArcArtifactModule\$JavaFixtureCommand"
private const val GATED_ROUTE = "/api/fixtures/java-fixture-command"
private const val PROOF_HEADER = "x-test-authproxy-rehearsal"

private fun post(port: Int, headers: Map<String, String>): HttpResponse<String> {
    val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$GATED_ROUTE"))
        .POST(HttpRequest.BodyPublishers.ofString("""{"value":"hello"}"""))
        .header("Content-Type", "application/json")
        .timeout(Duration.ofSeconds(10))
    headers.forEach(request::header)
    return HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build().send(request.build(), HttpResponse.BodyHandlers.ofString())
}

private fun gatedFixture(memory: InMemoryAvailability) = AvailabilityOptions(
    AvailabilityDefinition(parts = mapOf(GATED_COMMAND to listOf(AvailabilityExpression.availableFor("Plus")))),
    memory,
    memory
)

@SpringBootTest(classes = [ArcRehearsalDevelopmentHostingTests.Application::class], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("development")
internal class ArcRehearsalDevelopmentHostingTests {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var availability: AvailabilityService

    @Test
    fun `a Development host accepts the rehearsal header from an anonymous caller`() {
        assertEquals(403, post(port, emptyMap()).statusCode())
        assertEquals(200, post(port, mapOf(RehearsalHeaders.REHEARSAL to "Staging")).statusCode())
        assertEquals(403, post(port, mapOf(RehearsalHeaders.REHEARSAL to "Demo")).statusCode())
    }

    @Test
    fun `a Development host lets the caller widen with overrides`() {
        val on = AvailabilityOverrideEncoding.encode(availability.overrideManifest, mapOf("audience:Plus" to AvailabilitySwitch.On))
        assertEquals(200, post(port, mapOf(RehearsalHeaders.AVAILABILITY_OVERRIDES to on)).statusCode())
    }

    @Test
    fun `the declared rehearsals are open in Development`() {
        val response = HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/.cratis/rehearsals")).GET().build(),
            HttpResponse.BodyHandlers.ofString()
        )
        assertEquals(200, response.statusCode(), response.body())
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = [ServletWebSecurityAutoConfiguration::class, UserDetailsServiceAutoConfiguration::class])
    class Application {
        @Bean
        fun javaFixtureModule(): ArcArtifactModule = JavaFixtureArcArtifactModule()

        @Bean
        fun memory(): InMemoryAvailability = InMemoryAvailability()

        @Bean
        fun availability(memory: InMemoryAvailability): AvailabilityOptions = gatedFixture(memory)

        @Bean
        fun staging(): RehearsalDefinition = rehearsal("Staging") { grants("Plus") }
    }
}

@SpringBootTest(
    classes = [ArcRehearsalProofHostingTests.Application::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["cratis.arc.switching.allow-rehearsal-switching=true"]
)
internal class ArcRehearsalProofHostingTests {
    @LocalServerPort
    var port: Int = 0

    @Test
    fun `behind AuthProxy a rehearsal header without the proof is refused even when switching is allowed`() {
        assertEquals(403, post(port, mapOf(RehearsalHeaders.REHEARSAL to "Staging")).statusCode())
    }

    @Test
    fun `behind AuthProxy what the proof covers is trusted as written`() {
        assertEquals(200, post(port, mapOf(PROOF_HEADER to "Staging")).statusCode())
        assertEquals(200, post(port, mapOf(PROOF_HEADER to "Staging", RehearsalHeaders.REHEARSAL to "Other")).statusCode())
    }

    @Test
    fun `behind AuthProxy a proof of an undeclared rehearsal is refused`() {
        assertEquals(403, post(port, mapOf(PROOF_HEADER to "Demo")).statusCode())
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = [ServletWebSecurityAutoConfiguration::class, UserDetailsServiceAutoConfiguration::class])
    class Application {
        @Bean
        fun javaFixtureModule(): ArcArtifactModule = JavaFixtureArcArtifactModule()

        @Bean
        fun memory(): InMemoryAvailability = InMemoryAvailability()

        @Bean
        fun availability(memory: InMemoryAvailability): AvailabilityOptions = gatedFixture(memory)

        @Bean
        fun staging(): RehearsalDefinition = rehearsal("Staging") { grants("Plus") }

        // Stands in for verifying the AuthProxy forwarded-identity proof.
        @Bean
        fun proofVerifier(): ArcRehearsalProofVerifier = ArcRehearsalProofVerifier { request ->
            request.getHeader(PROOF_HEADER)?.let { ForwardedRehearsalProof(it, null, "none") }
        }
    }
}
