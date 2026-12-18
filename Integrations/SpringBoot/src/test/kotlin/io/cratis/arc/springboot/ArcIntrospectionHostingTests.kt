// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.authentication.AuthenticationHandler
import io.cratis.arc.authentication.AuthenticationResult
import io.cratis.arc.authorization.ArcPrincipal
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.test.context.ActiveProfiles

private const val COMMANDS = "/.cratis/commands"
private const val QUERIES = "/.cratis/queries"
private const val MANIFEST = "/.cratis/authorization"

@SpringBootTest(
    classes = [IntrospectionTestApplication::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["cratis.arc.introspection.roles=Auditor, DiscoveryReader"],
)
@ActiveProfiles("development")
internal class ArcRestrictedIntrospectionHostingTests {
    @LocalServerPort
    private var port: Int = 0

    @ParameterizedTest
    @ValueSource(strings = [COMMANDS, QUERIES, MANIFEST])
    fun `discovery requires one configured role even in development`(route: String) {
        assertEquals(401, get(port, route, token = null))
        assertEquals(403, get(port, route, token = "other"))
        assertEquals(200, get(port, route, token = "auditor"))
        assertEquals(200, get(port, route, token = "reader"))
    }
}

@SpringBootTest(
    classes = [IntrospectionTestApplication::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["cratis.arc.introspection.enabled=false", "cratis.arc.introspection.roles=Auditor"],
)
internal class ArcDisabledIntrospectionHostingTests {
    @LocalServerPort
    private var port: Int = 0

    @ParameterizedTest
    @ValueSource(strings = [COMMANDS, QUERIES, MANIFEST])
    fun `disabled discovery is not mapped even for a caller with a discovery role`(route: String) {
        assertEquals(404, get(port, route, token = "auditor"))
    }
}

@SpringBootConfiguration
@EnableAutoConfiguration(exclude = [ServletWebSecurityAutoConfiguration::class, UserDetailsServiceAutoConfiguration::class])
internal class IntrospectionTestApplication {
    @Bean
    fun authenticationHandler(): AuthenticationHandler = AuthenticationHandler { context ->
        when (context.header("Authorization")) {
            "Bearer auditor" -> authenticated("auditor", "Auditor")
            "Bearer reader" -> authenticated("reader", "DiscoveryReader")
            "Bearer other" -> authenticated("other", "OtherRole")
            else -> AuthenticationResult.ANONYMOUS
        }
    }

    private fun authenticated(name: String, role: String) =
        AuthenticationResult.succeeded(ArcPrincipal(name, true, setOf(role), name))
}

private val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build()

private fun get(port: Int, route: String, token: String?): Int {
    val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$route"))
        .GET()
        .timeout(Duration.ofSeconds(10))
    token?.let { request.header("Authorization", "Bearer $it") }
    return http.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode()
}
