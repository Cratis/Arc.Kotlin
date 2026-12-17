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
import io.cratis.arc.authorization.AuthorizationPolicy
import io.cratis.arc.authorization.AuthorizationResult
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
import io.cratis.arc.switching.AvailabilityOverridePermission
import jakarta.servlet.DispatcherType
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.net.http.WebSocketHandshakeException
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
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
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper

@SpringBootTest(
    classes = [ArcRehearsalHostingTests.Application::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["cratis.arc.switching.allow-rehearsal-switching=true"]
)
internal class ArcRehearsalHostingTests {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var objectMapper: ObjectMapper

    @Autowired
    lateinit var availability: AvailabilityService

    @Autowired
    lateinit var rehearsalFilter: FilterRegistrationBean<ArcRehearsalFilter>

    private val slice: String by lazy {
        "part:" + AvailabilityLayers.pathsOf(availability.partOfCommand(COMMAND)!!).last()
    }

    private val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build()

    @BeforeEach
    fun clear() = audited.clear()

    private fun send(
        path: String,
        token: String? = TESTER,
        rehearsal: String? = null,
        configure: HttpRequest.Builder.() -> Unit = {}
    ): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
            .header("Content-Type", "application/json")
            .timeout(Duration.ofSeconds(10))
        token?.let { request.header("Authorization", "Bearer $it") }
        rehearsal?.let { request.header(RehearsalHeaders.REHEARSAL, it) }
        return http.send(request.apply(configure).build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun strings(node: JsonNode): List<String> = node.iterator().asSequence().map(JsonNode::asString).toList()

    private fun json(response: HttpResponse<String>): JsonNode = objectMapper.readTree(response.body())

    private fun execute(
        rehearsal: String? = null,
        token: String? = TESTER,
        overrides: String? = null,
        expected: List<String> = emptyList()
    ) = send(COMMAND_ROUTE, token, rehearsal) {
        POST(HttpRequest.BodyPublishers.ofString("""{"value":"hello"}"""))
        overrides?.let { header(RehearsalHeaders.AVAILABILITY_OVERRIDES, it) }
        expected.forEach { header(EXPECTED_REHEARSAL, it) }
    }

    private fun unavailable(rehearsal: String? = null): List<String> {
        val response = send("/.cratis/availability?waitForFirstResult=true&waitForFirstResultTimeout=5", rehearsal = rehearsal)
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
    fun `a rehearsal the caller may not select is refused with 403 and why, and the refusal is audited`() {
        fun refusal(response: HttpResponse<String>): String {
            assertEquals(403, response.statusCode(), response.body())
            return json(response).path("refusal").asString()
        }
        assertEquals("forbidden", refusal(execute("Staging", token = OTHER)))
        assertEquals("forbidden", refusal(execute("Staging", token = null)))
        assertEquals("not-available", refusal(execute("Closed")))
        assertEquals("undeclared", refusal(execute("Demo")))
        assertEquals("undeclared", refusal(execute("Production")))
        assertEquals(
            listOf(
                AuditRecord(AuditAction.RehearsalSelectionRefused, "bob", null, "Staging", refusal = "forbidden"),
                AuditRecord(AuditAction.RehearsalSelectionRefused, "ada", null, "Closed", refusal = "not-available"),
                AuditRecord(AuditAction.RehearsalSelectionRefused, "ada", null, "Demo", refusal = "undeclared")
            ),
            audited.toList()
        )
    }

    @ParameterizedTest
    @CsvSource("Staging,' sTaGiNg '", ",production")
    fun `a request runs when its expectation matches the resolved context`(rehearsal: String?, expected: String) {
        val response = send("/.cratis/me", rehearsal = rehearsal) { header(EXPECTED_REHEARSAL, expected) }

        assertEquals(200, response.statusCode(), response.body())
        assertEquals(rehearsal, json(response).path("rehearsal").stringValue())
    }

    @ParameterizedTest
    @CsvSource(
        "Staging,Demo,1",
        "Staging,production,1",
        ",Staging,1",
        ", '',1",
        "Staging,Staging,2"
    )
    fun `a mismatched expectation never selects a rehearsal, runs the command or is audited`(
        rehearsal: String?, expected: String, count: Int
    ) {
        val invocations = JavaFixtureArcArtifactModule.INVOCATIONS.get()
        val response = execute(rehearsal, expected = List(count) { expected })

        assertEquals(409, response.statusCode(), response.body())
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(null))
        val effective = rehearsal ?: "production"
        assertEquals(objectMapper.readTree("""{"refusal":"rehearsal-mismatch","effective":"$effective"}"""), json(response))
        assertEquals(invocations, JavaFixtureArcArtifactModule.INVOCATIONS.get())
        assertTrue(audited.isEmpty())
    }

    @Test
    fun `a policy-refused rehearsal gets its 403 before its expectation is checked`() {
        val response = execute("Staging", token = OTHER, expected = listOf("Demo"))

        assertEquals(403, response.statusCode(), response.body())
        assertEquals("forbidden", json(response).path("refusal").asString())
        assertEquals(AuditRecord(AuditAction.RehearsalSelectionRefused, "bob", null, "Staging", refusal = "forbidden"), audited.single())
    }

    @ParameterizedTest
    @CsvSource("Staging,409", "' pRoDuCtIoN ',200")
    fun `redispatch checks the expectation against the cached context`(expected: String, status: Int) {
        val filter = checkNotNull(rehearsalFilter.filter)
        val request = MockHttpServletRequest("POST", COMMAND_ROUTE).apply { addHeader(EXPECTED_REHEARSAL, expected) }
        filter.doFilter(request, MockHttpServletResponse(), MockFilterChain())
        request.dispatcherType = DispatcherType.ASYNC
        val response = MockHttpServletResponse()
        val redispatch = MockFilterChain()

        filter.doFilter(request, response, redispatch)

        assertEquals(status, response.status)
        assertEquals(status == 200, redispatch.request != null)
        assertTrue(audited.isEmpty())
    }

    @Test
    fun `a WebSocket handshake with a mismatch is refused before upgrade`() {
        val failure = assertThrows(ExecutionException::class.java) {
            http.newWebSocketBuilder()
                .header(EXPECTED_REHEARSAL, "Staging")
                .buildAsync(URI.create("ws://127.0.0.1:$port/.cratis/queries/ws"), object : WebSocket.Listener {})
                .get(10, TimeUnit.SECONDS)
                .abort()
        }

        assertEquals(409, assertInstanceOf(WebSocketHandshakeException::class.java, failure.cause).response.statusCode())
    }

    @Test
    fun `an SSE request with a mismatch is refused before the stream opens`() {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/.cratis/queries/sse"))
            .header("Accept", "text/event-stream")
            .header(EXPECTED_REHEARSAL, "Staging")
            .timeout(Duration.ofSeconds(10))
            .GET().build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofInputStream())

        response.body().use { assertEquals(409, response.statusCode()) }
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
    fun `the declared rehearsals are listed to an authenticated caller with whether it may select each`() {
        assertEquals(401, send("/.cratis/rehearsals", token = null).statusCode())
        val response = send("/.cratis/rehearsals")
        assertEquals(200, response.statusCode(), response.body())
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(""))
        val (closed, staging) = json(response).iterator().asSequence().toList()
        assertEquals("Staging", staging.path("name").asString())
        assertEquals(listOf("Plus"), strings(staging.path("grants")))
        assertEquals(listOf("Fleet/Billing"), strings(staging.path("suspends")))
        assertEquals("selectable", staging.path("access").asString())
        assertEquals("not-available", closed.path("access").asString())
        val forOther = json(send("/.cratis/rehearsals", token = OTHER)).iterator().asSequence().toList()
        assertEquals(listOf("not-available", "forbidden"), forOther.map { it.path("access").asString() })
    }

    @Test
    fun `the confirmation endpoint tells AuthProxy what the caller may select, and audits the selection`() {
        val response = send("/.cratis/rehearsals/selectable?purpose=select&rehearsal=Staging")
        assertEquals(200, response.statusCode(), response.body())
        assertEquals(listOf("Staging"), strings(json(response).path("rehearsals")))
        assertEquals("narrow", json(response).path("overridePermission").asString())
        assertEquals(AuditRecord(AuditAction.RehearsalSelectionConfirmed, "ada", null, "Staging", "narrow"), audited.single())

        val other = send("/.cratis/rehearsals/selectable?purpose=revalidate&rehearsal=Staging", token = OTHER)
        assertEquals(emptyList<String>(), strings(json(other).path("rehearsals")))
        assertEquals("forbidden", json(other).path("refusal").asString())
        assertEquals(AuditRecord(AuditAction.RehearsalRevalidationRefused, "bob", null, "Staging", "none", "forbidden"), audited.last())

        val closed = send("/.cratis/rehearsals/selectable?purpose=select&rehearsal=Closed")
        assertEquals("not-available", json(closed).path("refusal").asString())
        assertEquals("not-available", audited.last().refusal)

        assertEquals(400, send("/.cratis/rehearsals/selectable?purpose=other").statusCode())
        assertEquals(401, send("/.cratis/rehearsals/selectable?purpose=select", token = null).statusCode())
    }

    @Test
    fun `the identity tells the current rehearsal and what the caller can switch`() {
        val response = send("/.cratis/me", rehearsal = "Staging")
        assertEquals(200, response.statusCode(), response.body())
        val identity = json(response)
        assertEquals("Staging", identity.path("rehearsal").asString())
        assertEquals("ada", identity.path("details").path("name").asString())
        val switching = identity.path("switching")
        assertEquals("fixed", switching.path("tenant").asString())
        assertEquals("selectable", switching.path("rehearsal").asString())
        assertEquals("fixed", switching.path("user").asString())
        assertEquals("narrow", switching.path("overrides").asString())

        val production = json(send("/.cratis/me", token = OTHER))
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
        val inProduction = json(send("/.cratis/availability/model") { header(RehearsalHeaders.AVAILABILITY_OVERRIDES, off) })
        assertTrue(inProduction.path("overrides").path("disabledPaths").isEmpty)
        val response = send("/.cratis/availability/model", rehearsal = "Staging") { header(RehearsalHeaders.AVAILABILITY_OVERRIDES, off) }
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
            suspends("Fleet/Billing")
            availableFor("Rehearsers")
            authorize("RehearsalUsers")
            allowsOverrides(AvailabilityOverridePermission.Narrow) { it.authorize("RehearsalUsers") }
        }

        @Bean
        fun closed(): RehearsalDefinition = rehearsal("Closed") { availableFor("Nobody") }

        @Bean("RehearsalUsers")
        fun rehearsalUsers(): AuthorizationPolicy = AuthorizationPolicy { principal ->
            if (principal.isInRole("Tester")) AuthorizationResult.success() else AuthorizationResult.failure("Testers only.")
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
        const val EXPECTED_REHEARSAL = "x-cratis-expected-rehearsal"
        val audited = CopyOnWriteArrayList<AuditRecord>()
    }
}
