// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.artifacts.ArcArtifactModule
import io.cratis.arc.authentication.AuthenticationHandler
import io.cratis.arc.authentication.AuthenticationResult
import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.authorization.Role
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper

@SpringBootTest(
    classes = [ArcAuthorizationManifestHostingTests.Application::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT
)
internal class ArcAuthorizationManifestHostingTests {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var objectMapper: ObjectMapper

    private val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build()

    private fun get(token: String?, route: String = "/.cratis/authorization"): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$route"))
            .GET()
            .timeout(Duration.ofSeconds(10))
        token?.let { request.header("Authorization", "Bearer $it") }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    @Test
    fun `the manifest needs a caller that is signed in outside Development`() {
        assertEquals(401, get(null).statusCode())
    }

    @ParameterizedTest
    @ValueSource(strings = ["/.cratis/commands", "/.cratis/queries"])
    fun `catalogs remain anonymously accessible by default outside Development`(route: String) {
        assertEquals(200, get(null, route).statusCode())
    }

    @Test
    fun `the manifest serves the declared roles and what the operations require`() {
        val response = get("ada")

        assertEquals(200, response.statusCode(), response.body())
        val manifest: JsonNode = objectMapper.readTree(response.body())
        val maintainer = manifest.path("roles").values().first { it.path("name").stringValue() == "Maintainer" }
        assertEquals("Runs the workspace", maintainer.path("description").asString())
        assertEquals(listOf("Reader"), maintainer.path("carries").values().map { it.stringValue() })
        assertEquals(true, maintainer.path("operatorOnly").asBoolean())
        assertEquals(true, manifest.path("operations").isArray)
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = [ServletWebSecurityAutoConfiguration::class, UserDetailsServiceAutoConfiguration::class])
    class Application {
        @Bean
        fun javaFixtureModule(): ArcArtifactModule = JavaFixtureArcArtifactModule()

        @Bean
        fun maintainer(): Role = Maintainer()

        @Bean
        fun authenticationHandler(): AuthenticationHandler = AuthenticationHandler { context ->
            when (context.header("Authorization")) {
                "Bearer ada" -> AuthenticationResult.succeeded(ArcPrincipal("ada", true, emptySet(), "ada"))
                else -> AuthenticationResult.ANONYMOUS
            }
        }
    }

    class Reader : Role("Reads the workspace")

    class Maintainer : Role("Runs the workspace", listOf(Reader::class), operatorOnly = true)
}
