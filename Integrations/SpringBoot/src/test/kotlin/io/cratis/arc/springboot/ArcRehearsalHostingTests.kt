// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.artifacts.ArcArtifactModule
import io.cratis.arc.auditing.Audit
import io.cratis.arc.auditing.AuditAction
import io.cratis.arc.auditing.AuditRecord
import io.cratis.arc.authentication.AuthenticationHandler
import io.cratis.arc.authentication.AuthenticationResult
import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.availability.AvailabilityDefinition
import io.cratis.arc.availability.AvailabilityExpression
import io.cratis.arc.availability.AvailabilityLayers
import io.cratis.arc.availability.AvailabilityOptions
import io.cratis.arc.availability.AvailabilityOverrideEncoding
import io.cratis.arc.availability.AvailabilityService
import io.cratis.arc.availability.AvailabilitySwitch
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
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper

@SpringBootTest(
    classes = [ArcRehearsalHostingTests.Application::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "cratis.arc.switching.allow-rehearsal-switching=true",
        "cratis.arc.switching.rehearsal-roles=Tester",
        "cratis.arc.switching.override-permission=narrow",
        "cratis.arc.switching.override-roles=Tester"
    ]
)
internal class ArcRehearsalHostingTests {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var objectMapper: ObjectMapper

    @Autowired
    lateinit var availability: AvailabilityService

    private val slice: String by lazy {
        "part:" + AvailabilityLayers.pathsOf(availability.partOfCommand(COMMAND)!!).last()
    }

    private val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build()

    @BeforeEach
    fun clear() = audited.clear()

    private fun send(
        method: String,
        path: String,
        token: String? = TESTER,
        rehearsal: String? = null,
        overrides: String? = null,
        body: String? = null
    ): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
            .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
            .header("Content-Type", "application/json")
            .timeout(Duration.ofSeconds(10))
        token?.let { request.header("Authorization", "Bearer $it") }
        rehearsal?.let { request.header(RehearsalHeaders.REHEARSAL, it) }
        overrides?.let { request.header(RehearsalHeaders.AVAILABILITY_OVERRIDES, it) }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun strings(node: JsonNode): List<String> = node.iterator().asSequence().map(JsonNode::asString).toList()

    private fun json(response: HttpResponse<String>): JsonNode = objectMapper.readTree(response.body())

    private fun execute(rehearsal: String? = null, token: String? = TESTER, overrides: String? = null) =
        send("POST", COMMAND_ROUTE, token, rehearsal, overrides, """{"value":"hello"}""")

    private fun unavailable(rehearsal: String? = null): List<String> {
        val response = send("GET", "/.cratis/availability?waitForFirstResult=true&waitForFirstResultTimeout=5", rehearsal = rehearsal)
        assertEquals(200, response.statusCode(), response.body())
        return json(response).path("data").path("unavailable").iterator().asSequence().map { it.path("name").asString() }.toList()
    }

    @Test
    fun `the rehearsal preset makes a gated command available in the rehearsal only, and the access is audited`() {
        assertEquals(403, execute().statusCode())
        val inStaging = execute("staging")
        assertEquals(200, inStaging.statusCode(), inStaging.body())
        assertTrue(json(inStaging).path("isSuccess").asBoolean(), inStaging.body())
        assertTrue(audited.any { it.action == AuditAction.NonDefaultContextAccepted && it.rehearsal == "Staging" && it.subject == "ada" })
    }

    @Test
    fun `the rehearsal follows an observable query into its coroutine`() {
        assertTrue(unavailable().contains(COMMAND))
        assertFalse(unavailable("Staging").contains(COMMAND))
    }

    @Test
    fun `a rehearsal the caller may not select or the application does not declare is refused with 403`() {
        assertEquals(403, execute("Staging", token = OTHER).statusCode())
        assertEquals(403, execute("Staging", token = null).statusCode())
        assertEquals(403, execute("Demo").statusCode())
        assertEquals(403, execute("Production").statusCode())
    }

    @Test
    fun `a narrowing caller can switch a part off for its own request, never on`() {
        val off = AvailabilityOverrideEncoding.encode(availability.overrideManifest, mapOf(slice to AvailabilitySwitch.Off))
        val on = AvailabilityOverrideEncoding.encode(availability.overrideManifest, mapOf(slice to AvailabilitySwitch.On))
        assertEquals(403, execute("Staging", overrides = off).statusCode())
        assertEquals(403, execute(overrides = on).statusCode())
        assertTrue(audited.any { it.action == AuditAction.AvailabilityOverridesUsed && it.detail == "narrow" })
    }

    @Test
    fun `the declared rehearsals are listed to an authenticated caller`() {
        assertEquals(401, send("GET", "/.cratis/rehearsals", token = null).statusCode())
        val response = send("GET", "/.cratis/rehearsals")
        assertEquals(200, response.statusCode(), response.body())
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(""))
        val staging = json(response).iterator().asSequence().single()
        assertEquals("Staging", staging.path("name").asString())
        assertEquals(listOf("Plus"), strings(staging.path("grants")))
        assertEquals(listOf("Fleet/Billing"), strings(staging.path("suspends")))
    }

    @Test
    fun `the confirmation endpoint tells AuthProxy what the caller may select, and audits the selection`() {
        val response = send("GET", "/.cratis/rehearsals/selectable?purpose=select&rehearsal=Staging")
        assertEquals(200, response.statusCode(), response.body())
        assertEquals(listOf("Staging"), strings(json(response).path("rehearsals")))
        assertEquals("narrow", json(response).path("overridePermission").asString())
        assertEquals(AuditRecord(AuditAction.RehearsalSelectionConfirmed, "ada", null, "Staging", "narrow"), audited.single())

        val other = send("GET", "/.cratis/rehearsals/selectable?purpose=revalidate&rehearsal=Staging", token = OTHER)
        assertEquals(emptyList<String>(), strings(json(other).path("rehearsals")))
        assertEquals(AuditAction.RehearsalRevalidationRefused, audited.last().action)

        assertEquals(400, send("GET", "/.cratis/rehearsals/selectable?purpose=other").statusCode())
        assertEquals(401, send("GET", "/.cratis/rehearsals/selectable?purpose=select", token = null).statusCode())
    }

    @Test
    fun `the identity tells the current rehearsal and what the caller can switch`() {
        val response = send("GET", "/.cratis/me", rehearsal = "Staging")
        assertEquals(200, response.statusCode(), response.body())
        val identity = json(response)
        assertEquals("Staging", identity.path("rehearsal").asString())
        assertEquals("ada", identity.path("details").path("name").asString())
        val switching = identity.path("switching")
        assertEquals("fixed", switching.path("tenant").asString())
        assertEquals("selectable", switching.path("rehearsal").asString())
        assertEquals("fixed", switching.path("user").asString())
        assertEquals("narrow", switching.path("overrides").asString())

        val production = json(send("GET", "/.cratis/me", token = OTHER))
        assertTrue(production.path("rehearsal").isNull)
        assertEquals("not-allowed", production.path("switching").path("rehearsal").asString())
        assertEquals("none", production.path("switching").path("overrides").asString())
    }

    @Test
    fun `the availability model reports the override entries and what the request may switch`() {
        val off = AvailabilityOverrideEncoding.encode(
            availability.overrideManifest,
            mapOf(slice to AvailabilitySwitch.Off, "audience:Plus" to AvailabilitySwitch.On)
        )
        val response = send("GET", "/.cratis/availability/model", overrides = off)
        assertEquals(200, response.statusCode(), response.body())
        val model = json(response)
        assertEquals(availability.overrideManifest.version, model.path("manifestVersion").asString())
        assertTrue(strings(model.path("entries")).containsAll(listOf("audience:Plus", slice)))
        assertEquals(listOf(slice.removePrefix("part:")), strings(model.path("overrides").path("disabledPaths")))
        assertTrue(model.path("overrides").path("enabledAudiences").isEmpty)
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
        fun staging(): RehearsalDefinition = rehearsal("Staging") {
            grants("Plus")
            suspends("Fleet/Billing")
        }

        @Bean
        fun audit(): Audit = Audit(audited::add)

        @Bean
        fun authenticationHandler(): AuthenticationHandler = AuthenticationHandler { context ->
            when (context.header("Authorization")) {
                "Bearer $TESTER" -> AuthenticationResult.succeeded(ArcPrincipal("ada", true, setOf("Tester"), "ada"))
                "Bearer $OTHER" -> AuthenticationResult.succeeded(ArcPrincipal("bob", true, emptySet(), "bob"))
                else -> AuthenticationResult.ANONYMOUS
            }
        }

        @Bean
        fun identityDetailsProvider(): IdentityDetailsProvider<Details> = object : IdentityDetailsProvider<Details> {
            override val detailsType: Class<Details> = Details::class.java
            override suspend fun provide(context: IdentityProviderContext): IdentityDetails<Details> =
                IdentityDetails(true, Details(context.name))
        }
    }

    data class Details(val name: String)

    private companion object {
        const val TESTER = "tester"
        const val OTHER = "other"
        const val COMMAND = "io.cratis.arc.springboot.JavaFixtureArcArtifactModule\$JavaFixtureCommand"
        const val COMMAND_ROUTE = "/api/fixtures/java-fixture-command"
        val audited = CopyOnWriteArrayList<AuditRecord>()
    }
}
