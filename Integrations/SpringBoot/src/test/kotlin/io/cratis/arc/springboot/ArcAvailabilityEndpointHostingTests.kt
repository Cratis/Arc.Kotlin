// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.artifacts.ArcArtifactModule
import io.cratis.arc.availability.AvailabilityDefinition
import io.cratis.arc.availability.AvailabilityExpression
import io.cratis.arc.availability.AvailabilityOptions
import io.cratis.arc.availability.InMemoryAvailability
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import tools.jackson.databind.ObjectMapper

@SpringBootTest(
    classes = [ArcAvailabilityEndpointHostingTests.Application::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT
)
internal class ArcAvailabilityEndpointHostingTests {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var memory: InMemoryAvailability

    @Autowired
    lateinit var objectMapper: ObjectMapper

    private val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build()

    @AfterEach
    fun reset() {
        memory.withdrawFromSystem("Plus")
    }

    private fun unavailable(): List<String> {
        val response = http.send(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/.cratis/availability?waitForFirstResult=true&waitForFirstResultTimeout=5"))
                .GET().build(),
            HttpResponse.BodyHandlers.ofString()
        )
        assertEquals(200, response.statusCode(), response.body())
        val envelope = objectMapper.readTree(response.body())
        assertTrue(envelope.path("isSuccess").asBoolean(), response.body())
        return envelope.path("data").path("unavailable").iterator().asSequence()
            .map { "${it.path("name").asString()}:${it.path("reason").asString()}" }
            .toList()
    }

    @Test
    fun `the endpoint lists what is not available to the caller, and follows the audiences`() {
        val gated = "io.cratis.arc.springboot.JavaFixtureArcArtifactModule\$JavaFixtureCommand:NotAvailable"
        assertTrue(unavailable().contains(gated), unavailable().toString())

        memory.grantToSystem("Plus")
        assertFalse(unavailable().any { it.startsWith("io.cratis.arc.springboot.JavaFixtureArcArtifactModule\$JavaFixtureCommand") })
    }

    @Test
    fun `the endpoint does not list itself`() {
        assertFalse(unavailable().any { it.contains("AvailableParts") })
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
            AvailabilityDefinition(
                parts = mapOf(
                    "io.cratis.arc.springboot.JavaFixtureArcArtifactModule\$JavaFixtureCommand" to
                        listOf(AvailabilityExpression.availableFor("Plus"))
                )
            ),
            memory,
            memory
        )
    }
}
