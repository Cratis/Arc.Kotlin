// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.queries.QueryHealthTracker
import io.cratis.arc.rehearsals.RehearsalDefinition
import io.cratis.arc.rehearsals.RehearsalHeaders
import io.cratis.arc.rehearsals.rehearsal
import java.io.BufferedReader
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Base64
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.test.context.ActiveProfiles
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper

@SpringBootTest(
    classes = [ArcObservableQueryHostingTests.Application::class, ArcSseInitialSubscriptionHostingTests.Rehearsals::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "cratis.arc.observable-queries.single-request-subscribe=true",
        "cratis.arc.observable-queries.keep-alive-interval=100ms",
        "cratis.arc.observable-queries.connection-timeout=5s",
        "cratis.arc.observable-queries.allowed-origins[0]=https://APP.example.:443/",
        "cratis.arc.observable-queries.allowed-origins[1]=https://bücher.example",
        "cratis.arc.tenancy.resolvers=header"
    ]
)
@ActiveProfiles("development")
internal class ArcSseInitialSubscriptionHostingTests {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var mapper: ObjectMapper

    @Autowired
    lateinit var health: QueryHealthTracker

    private val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build()

    @BeforeEach
    fun resetObservedContext() {
        ObservableFixtureModule.items.value = listOf(Item(1, "one"))
        ObservableFixtureModule.context.set(null)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "not!base64", "====", "QQ%25%25"])
    fun `bad base64url is rejected`(encoded: String) {
        assertRejected(400, encoded)
    }

    @Test
    fun `only equals signs are accepted as base64url padding`() {
        val padded = Base64.getUrlEncoder().encodeToString(initialJson().toByteArray(Charsets.UTF_8))
        assertRejected(400, padded.replace("=", "%25"))
        stream(padded).body().bufferedReader().use { assertConnectedThenResult(it) }
    }

    @ParameterizedTest
    @ValueSource(strings = [
        "not json", "null", "{}", """{"queryId":"q","request":{}}""",
        """{"queryId":"q","request":{"queryName":"x"},"revision":0}"""
    ])
    fun `bad subscription payload is rejected`(json: String) {
        assertRejected(400, base64Url(json))
    }

    @Test
    fun `the size cap applies to the encoded parameter before decoding`() {
        assertRejected(414, "!".repeat(4097))
        val json = initialJson()
        assertEquals(4096, base64Url(json.padEnd(3072)).length)
        stream(base64Url(json.padEnd(3072))).body().bufferedReader().use {
            assertConnectedThenResult(it)
        }
    }

    @ParameterizedTest
    @CsvSource(
        "https://elsewhere.example, same-origin", "null, same-origin", "https://app.example.:444, same-site",
        "'https://app.example.,https://elsewhere.example', same-origin", "https://app.example./other, same-site",
        ", CrOsS-SiTe"
    )
    fun `untrusted GETs are rejected before decoding even for large payloads`(origin: String?, fetchSite: String) {
        assertRejected(403, "!".repeat(4097), origin, fetchSite)
    }

    @ParameterizedTest
    @CsvSource("cross-site, cross-site", "same-site, CrOsS-SiTe", "'same-origin, cross-site',")
    fun `an Origin-less GET rejects any cross-site fetch metadata token`(first: String, second: String?) {
        val response = open(base64Url(initialJson()), null, first) {
            second?.let { header("Sec-Fetch-Site", it) }
        }
        response.body().use { assertEquals(403, response.statusCode()) }
    }

    @Test
    fun `an Origin-less same-site GET may subscribe on the same request`() {
        stream(base64Url(initialJson()), fetchSite = "same-site").body().bufferedReader().use {
            assertConnectedThenResult(it)
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["same-origin", "https://app.example.", "https://xn--bcher-kva.example"])
    fun `trusted origins may subscribe on the same request`(origin: String) {
        val actual = if (origin == "same-origin") "HTTP://127.0.0.1:$port/" else origin
        stream(base64Url(initialJson()), actual, fetchSite = "cross-site").body().bufferedReader().use {
            assertConnectedThenResult(it)
        }
    }

    @Test
    fun `the subscription uses the GET caller tenant rehearsal and revision and closes with the stream`() {
        val response = stream(base64Url(initialJson("secured")), configure = {
            header("Authorization", "Bearer good")
            header("x-cratis-tenant-id", "browser-tenant")
            header(RehearsalHeaders.REHEARSAL, "Staging")
        })
        val connectionId = response.body().bufferedReader().use { reader ->
            val id = assertConnectedThenResult(reader)
            val context = checkNotNull(ObservableFixtureModule.context.get())
            assertEquals("alice", context.principal.id)
            assertEquals("browser-tenant", context.tenantId)
            assertEquals("Staging", context.rehearsal.name?.value())
            assertTrue(health.snapshot().connections.any { it.connectionId == id && it.subscriptions.any { sub -> sub.subscriptionId == "q" } })
            id
        }
        val deadline = System.nanoTime() + Duration.ofSeconds(4).toNanos()
        while (health.snapshot().connections.any { it.connectionId == connectionId } && System.nanoTime() < deadline) {
            Thread.sleep(25)
        }
        assertTrue(health.snapshot().connections.none { it.connectionId == connectionId })
    }

    @Test
    fun `a denied subscription follows Connected with Unauthorized and never executes the query`() {
        stream(base64Url(initialJson("secured"))).body().bufferedReader().use { reader ->
            connected(reader)
            val denied = readMessage(reader)
            assertEquals("Unauthorized", denied.path("type").stringValue())
            assertEquals("q", denied.path("queryId").stringValue())
            assertEquals(7, denied.path("revision").intValue())
            repeat(2) { assertEquals("Ping", readMessage(reader).path("type").stringValue()) }
        }
        assertNull(ObservableFixtureModule.context.get())
    }

    @Test
    fun `a plain stream advertises the capability and still accepts legacy subscribe and unsubscribe`() {
        // No initial subscription: fetch metadata does not gate legacy connects.
        stream(fetchSite = "cross-site").body().bufferedReader().use { reader ->
            val id = connected(reader)
            val json = initialJson().replaceFirst("{", """{"connectionId":"$id",""")
            assertEquals(200, post("$OBSERVABLE_QUERY_SSE_ROUTE/subscribe", json))
            assertResult(nextResult(reader))
            assertEquals(200, post("$OBSERVABLE_QUERY_SSE_ROUTE/unsubscribe", """{"connectionId":"$id","queryId":"q","revision":8}"""))
            assertTrue(health.snapshot().connections.none { it.connectionId == id })
        }
    }

    private fun assertRejected(status: Int, encoded: String, origin: String? = null, fetchSite: String? = null) {
        val response = open(encoded, origin, fetchSite)
        response.body().use { assertEquals(status, response.statusCode()) }
        assertNull(ObservableFixtureModule.context.get())
    }

    private fun stream(
        encoded: String? = null,
        origin: String? = null,
        fetchSite: String? = null,
        configure: HttpRequest.Builder.() -> Unit = {}
    ): HttpResponse<InputStream> = open(encoded, origin, fetchSite, configure).also { assertEquals(200, it.statusCode()) }

    private fun open(
        encoded: String?,
        origin: String?,
        fetchSite: String?,
        configure: HttpRequest.Builder.() -> Unit = {}
    ): HttpResponse<InputStream> {
        val path = OBSERVABLE_QUERY_SSE_ROUTE + (encoded?.let { "?subscribe=$it" } ?: "")
        val request = HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(5)).header("Accept", "text/event-stream")
        origin?.let { request.header("Origin", it) }
        fetchSite?.let { request.header("Sec-Fetch-Site", it) }
        return http.send(request.apply(configure).GET().build(), HttpResponse.BodyHandlers.ofInputStream())
    }

    private fun connected(reader: BufferedReader): String {
        val first = readMessage(reader)
        assertEquals("Connected", first.path("type").stringValue())
        assertTrue(first.path("supportsSingleRequestSubscribe").booleanValue())
        return first.path("payload").stringValue()
    }

    private fun assertConnectedThenResult(reader: BufferedReader): String = connected(reader).also { assertResult(nextResult(reader)) }

    private fun nextResult(reader: BufferedReader): JsonNode =
        generateSequence { readMessage(reader) }.take(20).first { it.path("type").stringValue() != "Ping" }

    private fun assertResult(result: JsonNode) {
        assertEquals("QueryResult", result.path("type").stringValue())
        assertEquals("q", result.path("queryId").stringValue())
        assertEquals(7, result.path("revision").intValue())
        assertEquals("one", result.path("payload").path("data").path(0).path("value").stringValue())
    }

    private fun readMessage(reader: BufferedReader): JsonNode {
        while (true) {
            val line = checkNotNull(reader.readLine()) { "SSE stream closed before the expected frame" }
            if (line.startsWith("data: ")) return mapper.readTree(line.removePrefix("data: "))
        }
    }

    private fun post(path: String, json: String): Int = http.send(
        HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/json").timeout(Duration.ofSeconds(5))
            .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.discarding()
    ).statusCode()

    private fun uri(path: String): URI = URI.create("http://127.0.0.1:$port$path")

    @TestConfiguration
    class Rehearsals {
        @Bean
        fun staging(): RehearsalDefinition = rehearsal("Staging") { grants("Plus") }
    }
}

internal class ArcSseInitialSubscriptionOriginTests {
    @ParameterizedTest
    @CsvSource("null, cross-site, true", "https://elsewhere.example, cross-site, true", ", cross-site, false", ", same-site, true")
    fun `trimmed wildcard allows any explicit origin but not an originless cross-site request`(
        origin: String?, fetchSite: String, allowed: Boolean
    ) {
        val request = MockHttpServletRequest().apply {
            origin?.let { addHeader("Origin", it) }
            addHeader("Sec-Fetch-Site", fetchSite)
        }
        assertEquals(allowed, request.trustsInitialSubscription(listOf("  *  ")))
    }

    @ParameterizedTest
    @CsvSource("true, https://example.com, true", "true, http://example.com, false", "false, https://example.com, false")
    fun `same origin uses the servlet secure status and Host not raw forwarding headers`(
        secure: Boolean, origin: String, allowed: Boolean
    ) {
        val request = MockHttpServletRequest().apply {
            isSecure = secure
            addHeader("Host", "Example.COM")
            addHeader("Origin", origin)
            addHeader("X-Forwarded-Proto", "https")
            addHeader("X-Forwarded-Host", "example.com")
        }
        assertEquals(allowed, request.trustsInitialSubscription(emptyList()))
    }
}

internal fun initialJson(name: String = "observe"): String =
    """{"queryId":"q","revision":7,"request":{"queryName":"io.cratis.arc.springboot.ObservableFixture.$name","transferMode":"full"}}"""

internal fun base64Url(json: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray(Charsets.UTF_8))
