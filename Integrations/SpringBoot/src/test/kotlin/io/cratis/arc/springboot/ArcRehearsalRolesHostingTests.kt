// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.artifacts.ArcArtifactModule
import io.cratis.arc.authorization.AuthorizationPolicy
import io.cratis.arc.authorization.AuthorizationResult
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
import io.cratis.arc.switching.AvailabilityOverridePermission
import jakarta.servlet.DispatcherType
import jakarta.servlet.Filter
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.Principal
import java.time.Duration
import java.util.EnumSet
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper

/**
 * The deprecated `rehearsal-roles` setting narrows who may select a rehearsal, and the role is resolved by asking the servlet
 * container (`isUserInRole`) wherever the rehearsal principal is created: the rehearsal filter, the identity endpoint and the
 * rehearsal endpoints. The caller is authenticated by the container and passes the rehearsal's own authorization in every
 * case; only the role the container reports differs.
 */
@SpringBootTest(
    classes = [ArcRehearsalRolesHostingTests.Application::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "cratis.arc.switching.allow-rehearsal-switching=true",
        "cratis.arc.switching.rehearsal-roles=$REHEARSAL_ROLE"
    ]
)
internal class ArcRehearsalRolesHostingTests {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var objectMapper: ObjectMapper

    private val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build()

    private fun send(path: String, servletRole: String?, configure: HttpRequest.Builder.() -> Unit = {}): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer $TESTER")
            .timeout(Duration.ofSeconds(10))
        servletRole?.let { request.header(SERVLET_ROLE_HEADER, it) }
        return http.send(request.apply(configure).build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun json(response: HttpResponse<String>): JsonNode = objectMapper.readTree(response.body())

    private fun elements(node: JsonNode): List<JsonNode> = node.iterator().asSequence().toList()

    @ParameterizedTest
    @CsvSource("$REHEARSAL_ROLE,200,selectable", "Unrelated,403,forbidden", ",403,forbidden")
    fun `selecting a rehearsal needs the rehearsal role the servlet container reports`(
        servletRole: String?, status: Int, access: String
    ) {
        val command = send(COMMAND_ROUTE, servletRole) {
            header(RehearsalHeaders.REHEARSAL, "Staging")
            POST(HttpRequest.BodyPublishers.ofString("""{"value":"hello"}"""))
        }
        assertEquals(status, command.statusCode(), command.body())

        val rehearsals = send("/.cratis/rehearsals", servletRole)
        assertEquals(200, rehearsals.statusCode(), rehearsals.body())
        assertEquals(listOf(access), elements(json(rehearsals)).map { it.path("access").asString() }, rehearsals.body())

        val selectable = json(send("/.cratis/rehearsals/selectable?purpose=select&rehearsal=Staging", servletRole))
        assertEquals(if (status == 200) listOf("Staging") else emptyList(), elements(selectable.path("rehearsals")).map(JsonNode::asString))
        // The role is evidence for the narrowing check only: the override gate, which asks for exactly that role, never sees it.
        assertEquals("none", selectable.path("overridePermission").asString(), selectable.toString())

        val identity = json(send("/.cratis/me", servletRole))
        assertEquals(if (status == 200) "selectable" else "not-allowed", identity.path("switching").path("rehearsal").asString())
        assertEquals("none", identity.path("switching").path("overrides").asString(), identity.toString())
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = [ServletWebSecurityAutoConfiguration::class, UserDetailsServiceAutoConfiguration::class])
    class Application {
        @Bean
        fun javaFixtureModule(): ArcArtifactModule = JavaFixtureArcArtifactModule()

        @Bean
        fun memory(): InMemoryAvailability = InMemoryAvailability().also { it.grantToSystem("Rehearsers") }

        @Bean
        fun availability(memory: InMemoryAvailability): AvailabilityOptions = AvailabilityOptions(
            AvailabilityDefinition(parts = mapOf(COMMAND to listOf(AvailabilityExpression.availableFor("Plus")))),
            memory,
            memory
        )

        @Bean
        fun staging(): RehearsalDefinition = rehearsal("Staging") {
            grants("Plus")
            availableFor("Rehearsers")
            authorize("RehearsalUsers")
            allowsOverrides(AvailabilityOverridePermission.Widen) { it.authorize("Approvers") }
        }

        /** Widens for exactly the legacy rehearsal role: a gate the setting must never satisfy. */
        @Bean("Approvers")
        fun approvers(): AuthorizationPolicy = AuthorizationPolicy { principal ->
            if (principal.isInRole(REHEARSAL_ROLE)) AuthorizationResult.success() else AuthorizationResult.failure("Approvers only.")
        }

        @Bean("RehearsalUsers")
        fun rehearsalUsers(): AuthorizationPolicy = AuthorizationPolicy { principal ->
            if (principal.isAuthenticated) AuthorizationResult.success() else AuthorizationResult.failure("Signed-in callers only.")
        }

        /**
         * Stands in for a servlet container that authenticates the caller and knows its roles only through `isUserInRole`.
         * There is no Arc authentication handler, so nothing but the container reports the role.
         */
        @Bean
        fun servletContainerIdentity(): FilterRegistrationBean<Filter> = FilterRegistrationBean<Filter>(
            Filter { request, response, chain ->
                val http = request as HttpServletRequest
                val signedIn = http.getHeader("Authorization") == "Bearer $TESTER"
                val role = http.getHeader(SERVLET_ROLE_HEADER)
                chain.doFilter(
                    object : HttpServletRequestWrapper(http) {
                        override fun getUserPrincipal(): Principal? = if (signedIn) Principal { "ada" } else null
                        override fun getRemoteUser(): String? = if (signedIn) "ada" else null
                        override fun isUserInRole(name: String?): Boolean = signedIn && role != null && name == role
                    },
                    response
                )
            }
        ).apply {
            order = SERVLET_ROLES_FILTER_ORDER
            setDispatcherTypes(EnumSet.allOf(DispatcherType::class.java))
        }

        @Bean
        fun identityDetailsProvider(): IdentityDetailsProvider<Details> = object : IdentityDetailsProvider<Details> {
            override val detailsType: Class<Details> = Details::class.java
            override suspend fun provide(context: IdentityProviderContext): IdentityDetails<Details> =
                IdentityDetails(true, Details(context.name))
        }
    }

    data class Details(val name: String)
}

private const val REHEARSAL_ROLE = "Approver"
private const val TESTER = "tester"
private const val SERVLET_ROLE_HEADER = "x-test-servlet-role"
private const val SERVLET_ROLES_FILTER_ORDER = -200
private const val COMMAND = "io.cratis.arc.springboot.JavaFixtureArcArtifactModule\$JavaFixtureCommand"
private const val COMMAND_ROUTE = "/api/fixtures/java-fixture-command"
