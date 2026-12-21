// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.artifacts.ArcArtifactModule
import io.cratis.arc.authentication.AuthenticationFailureReason
import io.cratis.arc.authentication.AuthenticationHandler
import io.cratis.arc.authentication.AuthenticationResult
import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.identity.IdentityClaim
import io.cratis.arc.json.ArcObjectMapper
import io.cratis.arc.metadata.AuthorizationMetadata
import io.cratis.arc.metadata.ParameterDescriptor
import io.cratis.arc.metadata.QueryDescriptor
import io.cratis.arc.metadata.QueryParameterSource
import io.cratis.arc.metadata.RouteOptions
import io.cratis.arc.metadata.TypeShapeDescriptor
import io.cratis.arc.queries.CallerIdentityPart
import io.cratis.arc.queries.FullyQualifiedQueryName
import io.cratis.arc.queries.QueryCallerIdentity
import io.cratis.arc.queries.QueryContext
import io.cratis.arc.queries.QueryFilter
import io.cratis.arc.queries.QueryHttpMethodType
import io.cratis.arc.queries.QueryPerformer
import io.cratis.arc.queries.QueryTransportType
import io.cratis.arc.results.QueryResult
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.flowOf
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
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
import tools.jackson.databind.PropertyNamingStrategies
import tools.jackson.databind.json.JsonMapper

/**
 * Every transport takes the caller's identity only from the authenticated principal, refuses a caller without one
 * with 403 or an unauthorized frame before the query runs, and discards spoofed request values.
 */
@SpringBootTest(
    classes = [ArcCallerIdentityHostingTests.Application::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "spring.jackson.mapper.accept-case-insensitive-properties=true",
        "cratis.arc.endpoints.include-query-name-in-route=false",
        "cratis.arc.observable-queries.keep-alive-interval=200ms",
        "cratis.arc.observable-queries.single-request-subscribe=true",
        "cratis.arc.tenancy.resolvers=development",
        "cratis.arc.tenancy.fixed-tenant-id=caller-tenant"
    ]
)
internal class ArcCallerIdentityHostingTests {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var objectMapper: ObjectMapper

    @Autowired
    lateinit var transport: ArcObservableQueryTransport

    private val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build()
    private val sockets = mutableListOf<WebSocket>()
    private val streams = mutableListOf<HttpResponse<java.io.InputStream>>()

    @BeforeEach
    fun reset() {
        CallerFixture.invocations.set(0)
        CallerFixture.received.clear()
        CallerFixture.argumentKeys.clear()
        CallerFixture.filterSawKeys.clear()
    }

    @AfterEach
    fun cleanup() {
        sockets.forEach { runCatching { it.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(2, TimeUnit.SECONDS) } }
        streams.forEach { runCatching { it.body().close() } }
    }

    // HTTP GET

    @Test
    fun `GET refuses an anonymous caller with 403 before a malformed paging value or missing argument is parsed`() {
        val response = get("$HTTP_ROUTE?page=not-a-number&sortBy=;;&callerId=spoofed")

        assertEquals(403, response.statusCode(), response.body())
        assertFalse(objectMapper.readTree(response.body()).path("isAuthorized").booleanValue())
        assertEquals(0, CallerFixture.invocations.get())
    }

    @Test
    fun `GET refuses an authenticated caller with no sub claim`() {
        val response = get("$HTTP_ROUTE?count=1", NO_SUB)

        assertEquals(403, response.statusCode(), response.body())
        assertEquals(0, CallerFixture.invocations.get())
    }

    @Test
    fun `GET refuses a caller whose sub claim is only whitespace`() {
        val response = get("$HTTP_ROUTE?count=1", BLANK_SUB)

        assertEquals(403, response.statusCode(), response.body())
        assertEquals(0, CallerFixture.invocations.get())
    }

    @Test
    fun `GET injects the authenticated identity and discards spoofed keys in any casing before filters see them`() {
        val response = get("$HTTP_ROUTE?count=3&CALLERID=spoofed-id&callername=spoofed-name&CallerId=again", FULL)

        assertEquals(200, response.statusCode(), response.body())
        assertEquals("authenticated-id|pref", objectMapper.readTree(response.body()).path("data").stringValue())
        assertEquals(setOf("count"), CallerFixture.argumentKeys.single())
        assertEquals(setOf("count"), CallerFixture.filterSawKeys.single())
    }

    @Test
    fun `GET trims identity values and user name falls back to the principal name`() {
        val response = get("$HTTP_ROUTE?count=3", PADDED)

        assertEquals(200, response.statusCode(), response.body())
        assertEquals("  padded-id  |alice", objectMapper.readTree(response.body()).path("data").stringValue())
    }

    @Test
    fun `GET answers an anonymous caller of a protected caller identity query with 403 and never challenges or consults rehearsal`() {
        val plain = get(PROTECTED_ROUTE)
        val mismatch = http.send(
            HttpRequest.newBuilder(httpUri(PROTECTED_ROUTE)).header("X-Cratis-Rehearsal", "unknown-rehearsal")
                .header("X-Cratis-Expected-Rehearsal", "production").GET().build(),
            HttpResponse.BodyHandlers.ofString()
        )

        assertEquals(403, plain.statusCode(), plain.body())
        assertEquals(403, mismatch.statusCode(), mismatch.body())
        assertEquals(0, CallerFixture.invocations.get())
    }

    @ParameterizedTest
    @ValueSource(strings = [PROTECTED_ROUTE, "$PROTECTED_ROUTE;v=1"])
    fun `GET refuses an anonymous caller before checking for a rehearsal mismatch`(path: String) {
        val response = http.send(
            HttpRequest.newBuilder(httpUri(path)).header("X-Cratis-Expected-Rehearsal", "preview").GET().build(),
            HttpResponse.BodyHandlers.ofString()
        )

        assertEquals(403, response.statusCode(), response.body())
        assertFalse(objectMapper.readTree(response.body()).path("isAuthorized").booleanValue())
        assertEquals(0, CallerFixture.invocations.get())
    }

    @ParameterizedTest
    @ValueSource(strings = [PROTECTED_ROUTE, "$PROTECTED_ROUTE;v=1"])
    fun `GET keeps rejected credentials terminal with 401 on a protected caller identity query`(path: String) {
        val response = get(path, REJECTED)

        assertEquals(401, response.statusCode(), response.body())
        assertEquals(0, CallerFixture.invocations.get())
    }

    @ParameterizedTest
    @ValueSource(strings = [PROTECTED_ROUTE, "$PROTECTED_ROUTE;v=1"])
    fun `GET serves an authenticated caller of a protected caller identity query`(path: String) {
        val response = get(path, FULL)

        assertEquals(200, response.statusCode(), response.body())
        assertEquals("authenticated-id|pref", objectMapper.readTree(response.body()).path("data").stringValue())
    }

    // HTTP QUERY

    @Test
    fun `QUERY refuses an anonymous caller before the body is parsed`() {
        val response = http.send(
            HttpRequest.newBuilder(httpUri(HTTP_ROUTE)).header("Content-Type", "application/json")
                .method("QUERY", HttpRequest.BodyPublishers.ofString("{ this is not json")).build(),
            HttpResponse.BodyHandlers.ofString()
        )

        assertEquals(403, response.statusCode(), response.body())
        assertEquals(0, CallerFixture.invocations.get())
    }

    @Test
    fun `QUERY discards spoofed body arguments and injects the authenticated identity`() {
        val response = http.send(
            HttpRequest.newBuilder(httpUri(HTTP_ROUTE)).header("Content-Type", "application/json")
                .header("Authorization", FULL)
                .method(
                    "QUERY",
                    HttpRequest.BodyPublishers.ofString("""{"arguments":{"count":2,"CALLERID":"spoofed","callerName":"spoofed"}}""")
                ).build(),
            HttpResponse.BodyHandlers.ofString()
        )

        assertEquals(200, response.statusCode(), response.body())
        assertEquals("authenticated-id|pref", objectMapper.readTree(response.body()).path("data").stringValue())
        assertEquals(setOf("count"), CallerFixture.filterSawKeys.single())
    }

    // Observable: wait-for-first, direct SSE, direct WebSocket

    @Test
    fun `wait-for-first refuses an anonymous caller with 403 and serves an authenticated one`() {
        assertEquals(403, get("$OBSERVABLE_ROUTE?waitForFirstResult=true&waitForFirstResultTimeout=oops&callerId=x").statusCode())
        assertEquals(0, CallerFixture.invocations.get())

        val served = get("$OBSERVABLE_ROUTE?count=1&CALLERID=spoofed&waitForFirstResult=true&waitForFirstResultTimeout=2", FULL)
        assertEquals(200, served.statusCode(), served.body())
        assertEquals("authenticated-id|pref", objectMapper.readTree(served.body()).path("data").path(0).path("value").stringValue())
        assertEquals(setOf("count"), CallerFixture.argumentKeys.single())
    }

    @Test
    fun `direct SSE refuses an anonymous caller with 403 and serves an authenticated one`() {
        val refused = http.send(
            HttpRequest.newBuilder(httpUri("$OBSERVABLE_ROUTE?callerId=spoofed&count=not-a-number&page=zzz&sortBy=;;")).header("Accept", "text/event-stream").GET().build(),
            HttpResponse.BodyHandlers.ofString()
        )
        assertEquals(403, refused.statusCode())
        assertEquals(0, CallerFixture.invocations.get())

        val sse = http.send(
            HttpRequest.newBuilder(httpUri("$OBSERVABLE_ROUTE?count=1&callerid=spoofed")).header("Accept", "text/event-stream")
                .header("Authorization", FULL).GET().build(),
            HttpResponse.BodyHandlers.ofInputStream()
        )
        streams.add(sse)
        assertEquals(200, sse.statusCode())
        val line = BufferedReader(sse.body().reader()).readLine()
        assertEquals("authenticated-id|pref", objectMapper.readTree(line.removePrefix("data: ")).path("data").path(0).path("value").stringValue())
        assertEquals(setOf("count"), CallerFixture.argumentKeys.single())
    }

    @Test
    fun `direct WebSocket refuses an anonymous caller at the handshake and serves an authenticated one`() {
        val failure = runCatching { openSocket("$OBSERVABLE_ROUTE?callerId=spoofed&count=not-a-number&page=zzz", null) }.exceptionOrNull()
        assertNotNull(failure)
        val handshake = generateSequence(failure) { it.cause }.filterIsInstance<java.net.http.WebSocketHandshakeException>().firstOrNull()
        assertNotNull(handshake, failure.toString())
        assertEquals(403, handshake!!.response.statusCode())
        assertEquals(0, CallerFixture.invocations.get())

        val socket = openSocket("$OBSERVABLE_ROUTE?count=1&CallerId=spoofed", FULL)
        val data = socket.await { it.path("type").stringValue() == "Data" }
        assertEquals("authenticated-id|pref", data.path("data").path("data").path(0).path("value").stringValue())
        assertEquals(setOf("count"), CallerFixture.argumentKeys.single())
    }

    @Test
    fun `direct WebSocket authenticates on a mixed namespace route when query names are omitted`() {
        val socket = openSocket("/api/mixed/observe-mixed?count=1", FULL)

        val data = socket.await { it.path("type").stringValue() == "Data" }
        assertEquals("authenticated-id|pref", data.path("data").path("data").path(0).path("value").stringValue())
    }

    // Observable: WebSocket hub and SSE subscribe

    @Test
    fun `WebSocket hub serves the Arc client's initial subscribe frame`() {
        val socket = openSocket(HUB_WS_ROUTE, FULL)
        socket.await { it.path("type").stringValue() == "Connected" }
        socket.send(
            """{"type":"Subscribe","queryId":"q-client","payload":{"queryName":"$OBSERVABLE_NAME","arguments":{"count":"1"}}}"""
        )
        val result = socket.await { it.path("queryId").isString && it.path("queryId").stringValue() == "q-client" }

        assertEquals("QueryResult", result.path("type").stringValue(), result.toString())
        assertEquals("authenticated-id|pref", result.path("payload").path("data").path(0).path("value").stringValue())
    }

    @Test
    fun `WebSocket hub answers an anonymous subscription Unauthorized before binding and strips spoofed keys otherwise`() {
        val anonymous = openSocket(HUB_WS_ROUTE, null)
        anonymous.await { it.path("type").stringValue() == "Connected" }
        anonymous.send(subscribeFrame("q-anon", """{"callerId":"spoofed"}""", OBSERVABLE_NAME))
        assertEquals("q-anon", anonymous.await { it.path("type").stringValue() == "Unauthorized" }.path("queryId").stringValue())
        anonymous.send(subscribeFrame("q-anon-malformed", """{"count":"not-a-number","page":"zzz"}""", OBSERVABLE_NAME))
        assertEquals(
            "q-anon-malformed",
            anonymous.await { it.path("type").stringValue() == "Unauthorized" && it.path("queryId").stringValue() == "q-anon-malformed" }
                .path("queryId").stringValue()
        )
        assertEquals(0, CallerFixture.invocations.get())

        val socket = openSocket(HUB_WS_ROUTE, FULL)
        socket.await { it.path("type").stringValue() == "Connected" }
        socket.send(subscribeFrame("q-ok", """{"count":1,"CALLERID":"spoofed","callerName":"spoofed"}""", OBSERVABLE_NAME))
        val result = socket.await { it.path("type").stringValue() == "QueryResult" && it.path("queryId").stringValue() == "q-ok" }
        assertEquals("authenticated-id|pref", result.path("payload").path("data").path(0).path("value").stringValue())
        assertEquals(setOf("count"), CallerFixture.argumentKeys.single())
    }

    @ParameterizedTest
    @ValueSource(strings = ["queryName", "QueryName"])
    fun `WebSocket hub answers Unauthorized before decoding paging`(queryNameProperty: String) {
        val anonymous = openSocket(HUB_WS_ROUTE, null)
        anonymous.await { it.path("type").stringValue() == "Connected" }
        anonymous.send(
            """{"type":"Subscribe","queryId":"q-paging","revision":1,"payload":{"$queryNameProperty":"$OBSERVABLE_NAME","page":{"bad":true},"pageSize":"zzz"}}"""
        )
        val answer = anonymous.await { it.path("queryId").stringValue() == "q-paging" }

        assertEquals("Unauthorized", answer.path("type").stringValue(), answer.toString())
        assertEquals(0, CallerFixture.invocations.get())
    }

    @ParameterizedTest
    @ValueSource(strings = ["queryName", "QueryName"])
    fun `WebSocket hub discards object valued caller identity arguments before decoding`(queryNameProperty: String) {
        val socket = openSocket(HUB_WS_ROUTE, FULL)
        socket.await { it.path("type").stringValue() == "Connected" }
        socket.send(subscribeFrame("q-obj", """{"count":1,"callerId":{"nested":[1]}}""", OBSERVABLE_NAME, queryNameProperty))
        val result = socket.await { it.path("queryId").stringValue() == "q-obj" }

        assertEquals("QueryResult", result.path("type").stringValue(), result.toString())
        assertEquals("authenticated-id|pref", result.path("payload").path("data").path(0).path("value").stringValue())
        assertEquals(setOf("count"), CallerFixture.argumentKeys.single())
    }

    @Test
    fun `WebSocket hub rejects ambiguous query name properties before checking caller identity`() {
        val anonymous = openSocket(HUB_WS_ROUTE, null)
        anonymous.await { it.path("type").stringValue() == "Connected" }
        anonymous.send(
            """{"type":"Subscribe","queryId":"q-decoy","revision":1,"payload":{"QueryName":"io.cratis.Nothing.missing","queryName":"$OBSERVABLE_NAME","transferMode":"full","arguments":{"count":1}}}"""
        )
        val answer = anonymous.await { it.path("queryId").stringValue() == "q-decoy" }

        assertEquals("Error", answer.path("type").stringValue(), answer.toString())
        assertEquals(0, CallerFixture.invocations.get())
    }

    @Test
    fun `SSE subscribe refuses an anonymous caller with 403 before a rehearsal mismatch`() {
        val stream = openSse(null)
        val connection = readSseMessage(stream.body().bufferedReader()).path("payload").stringValue()
        val body = subscribeBody(connection, "q", """{"count":1}""")
        val response = http.send(
            HttpRequest.newBuilder(httpUri(SSE_SUBSCRIBE_ROUTE)).header("Content-Type", "application/json")
                .header("X-Cratis-Expected-Rehearsal", "another-rehearsal")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
            HttpResponse.BodyHandlers.ofString()
        )

        assertEquals(403, response.statusCode(), response.body())
    }

    @Test
    fun `SSE subscribe refuses an anonymous caller with 403 before checking for an unknown connection`() {
        val request = MockHttpServletRequest("POST", SSE_SUBSCRIBE_ROUTE).apply {
            contentType = "application/json"
            setContent(subscribeBody("missing", "q", """{"count":1}""").toByteArray())
        }
        val response = MockHttpServletResponse()

        transport.sseSubscribeHandler().handleRequest(request, response)

        assertEquals(403, response.status)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `SSE subscribe refuses a different decoded query name before rehearsal`(hasDecoy: Boolean) {
        val response = http.send(
            HttpRequest.newBuilder(httpUri(SSE_SUBSCRIBE_ROUTE)).header("Content-Type", "application/json")
                .header("X-Cratis-Expected-Rehearsal", "another-rehearsal")
                .POST(HttpRequest.BodyPublishers.ofString(caseVariantSubscribeBody(hasDecoy))).build(),
            HttpResponse.BodyHandlers.ofString()
        )

        assertEquals(400, response.statusCode(), response.body())
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `SSE subscribe refuses a different decoded query name before connection lookup`(hasDecoy: Boolean) {
        val request = MockHttpServletRequest("POST", SSE_SUBSCRIBE_ROUTE).apply {
            contentType = "application/json"
            setContent(caseVariantSubscribeBody(hasDecoy).toByteArray())
        }
        val response = MockHttpServletResponse()

        transport.sseSubscribeHandler().handleRequest(request, response)

        assertEquals(400, response.status)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `SSE subscribe limits the body whether or not it has a content length`(chunked: Boolean) {
        val content = (subscribeBody("missing", "q", """{"count":1}""") + " ".repeat(1024 * 1024)).toByteArray()
        val body = if (chunked) HttpRequest.BodyPublishers.ofInputStream { ByteArrayInputStream(content) }
        else HttpRequest.BodyPublishers.ofByteArray(content)
        val response = http.send(
            HttpRequest.newBuilder(httpUri(SSE_SUBSCRIBE_ROUTE)).header("Content-Type", "application/json").POST(body).build(),
            HttpResponse.BodyHandlers.ofString()
        )

        assertEquals(413, response.statusCode(), response.body())
    }

    @Test
    fun `SSE subscribe refuses an anonymous caller with 403 before decoding typed values and strips object valued spoofed keys`() {
        val refusedStream = openSse(null)
        val refusedConnection = readSseMessage(BufferedReader(refusedStream.body().reader())).path("payload").stringValue()
        val refused = postJson(
            SSE_SUBSCRIBE_ROUTE,
            """{"connectionId":"$refusedConnection","queryId":"q","revision":1,"request":{"queryName":"$OBSERVABLE_NAME","page":{"bad":true}}}""",
            null
        )
        assertEquals(403, refused.statusCode(), refused.body())

        val stream = openSse(FULL)
        val reader = BufferedReader(stream.body().reader())
        val connectionId = readSseMessage(reader).path("payload").stringValue()
        val accepted = postJson(SSE_SUBSCRIBE_ROUTE, subscribeBody(connectionId, "q-obj", """{"count":1,"callerId":{"nested":1}}"""), FULL)
        assertEquals(200, accepted.statusCode(), accepted.body())
    }

    @Test
    fun `WebSocket hub answers an unidentified caller subscribing to an unknown query exactly as before`() {
        val anonymous = openSocket(HUB_WS_ROUTE, null)
        anonymous.await { it.path("type").stringValue() == "Connected" }
        anonymous.send(subscribeFrame("q-unknown", "{}", "io.cratis.Nothing.missing"))
        val error = anonymous.await { it.path("type").stringValue() == "Error" }
        assertEquals("q-unknown", error.path("queryId").stringValue())
        assertTrue(error.toString().contains("No performer found for query io.cratis.Nothing.missing"), error.toString())
    }

    @Test
    fun `SSE subscribe refuses an anonymous caller with 403 and serves an authenticated one without a 400 for spoofed keys`() {
        val refusedStream = openSse(null)
        val refusedReader = BufferedReader(refusedStream.body().reader())
        val refusedConnection = readSseMessage(refusedReader).path("payload").stringValue()
        val refused = postJson(
            SSE_SUBSCRIBE_ROUTE,
            subscribeBody(refusedConnection, "q-anon", """{"count":"not-a-number","callerId":"spoofed"}"""),
            null
        )
        assertEquals(403, refused.statusCode(), refused.body())
        assertEquals(0, CallerFixture.invocations.get())

        val stream = openSse(FULL)
        val reader = BufferedReader(stream.body().reader())
        val connectionId = readSseMessage(reader).path("payload").stringValue()
        val accepted = postJson(
            SSE_SUBSCRIBE_ROUTE,
            subscribeBody(connectionId, "q-ok", """{"count":1,"CallerId":"spoofed","CALLERNAME":"spoofed"}"""),
            FULL
        )
        assertEquals(200, accepted.statusCode(), accepted.body())
        val result = generateSequence { readSseMessage(reader) }.take(40).first { it.path("type").stringValue() == "QueryResult" }
        assertEquals("authenticated-id|pref", result.path("payload").path("data").path(0).path("value").stringValue())
        assertEquals(setOf("count"), CallerFixture.argumentKeys.single())
    }

    @Test
    fun `single-request SSE refuses a caller without identity before rehearsal and typed decoding`() {
        val path = initialSsePath(""""QueryName":"io.cratis.Nothing.missing","page":{"bad":true}""")
        val response = http.send(
            HttpRequest.newBuilder(httpUri(path)).header("X-Cratis-Expected-Rehearsal", "preview").GET().build(),
            HttpResponse.BodyHandlers.ofString()
        )

        assertEquals(403, response.statusCode(), response.body())
        assertFalse(objectMapper.readTree(response.body()).path("isAuthorized").booleanValue())
        assertEquals(0, CallerFixture.invocations.get())
    }

    @Test
    fun `single-request SSE keeps rejected credentials terminal`() {
        val response = get(initialSsePath(""""page":{"bad":true}"""), REJECTED)

        assertEquals(401, response.statusCode(), response.body())
        assertEquals(0, CallerFixture.invocations.get())
    }

    @Test
    fun `single-request SSE serves the authenticated identity after Connected and discards spoofed arguments`() {
        val path = initialSsePath(""""arguments":{"count":1,"CALLERID":{"nested":1},"callerName":"spoofed"}""")
        openSse(FULL, path).body().bufferedReader().use { reader ->
            assertEquals("Connected", readSseMessage(reader).path("type").stringValue())
            val result = generateSequence { readSseMessage(reader) }.take(40).first { it.path("type").stringValue() == "QueryResult" }
            assertEquals("authenticated-id|pref", result.path("payload").path("data").path(0).path("value").stringValue())
            assertEquals(setOf("count"), CallerFixture.argumentKeys.single())
        }
    }

    // helpers

    private fun get(path: String, authorization: String? = null): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(httpUri(path))
        if (authorization != null) builder.header("Authorization", authorization)
        return http.send(builder.GET().build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun openSse(authorization: String?, path: String = SSE_ROUTE): HttpResponse<java.io.InputStream> {
        val builder = HttpRequest.newBuilder(httpUri(path)).header("Accept", "text/event-stream")
        if (authorization != null) builder.header("Authorization", authorization)
        val response = http.sendAsync(builder.GET().build(), HttpResponse.BodyHandlers.ofInputStream()).get(5, TimeUnit.SECONDS)
        assertEquals(200, response.statusCode())
        streams.add(response)
        return response
    }

    private fun postJson(path: String, json: String, authorization: String?): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(httpUri(path)).header("Content-Type", "application/json")
        if (authorization != null) builder.header("Authorization", authorization)
        return http.send(builder.POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun openSocket(path: String, authorization: String?): Socket {
        val listener = Socket(objectMapper)
        val builder = http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(5))
        if (authorization != null) builder.header("Authorization", authorization)
        listener.socket = builder.buildAsync(URI.create("ws://127.0.0.1:$port$path"), listener).get(5, TimeUnit.SECONDS)
        sockets.add(listener.socket)
        return listener
    }

    private fun subscribeFrame(queryId: String, arguments: String, queryName: String, queryNameProperty: String = "queryName") =
        """{"type":"Subscribe","queryId":"$queryId","revision":1,"payload":{"$queryNameProperty":"$queryName","transferMode":"full","arguments":$arguments}}"""

    private fun subscribeBody(connectionId: String, queryId: String, arguments: String) =
        """{"connectionId":"$connectionId","queryId":"$queryId","revision":1,"request":{"queryName":"$OBSERVABLE_NAME","transferMode":"full","arguments":$arguments}}"""

    private fun caseVariantSubscribeBody(hasDecoy: Boolean): String {
        val decoy = if (hasDecoy) """"queryName":"io.cratis.Nothing.missing",""" else ""
        return """{"connectionId":"missing","queryId":"q","request":{$decoy"QueryName":"$OBSERVABLE_NAME"}}"""
    }

    private fun readSseMessage(reader: BufferedReader): JsonNode {
        while (true) {
            val line = reader.readLine()
            assertNotNull(line)
            if (line.startsWith("data: ")) return objectMapper.readTree(line.removePrefix("data: "))
        }
    }

    private fun httpUri(path: String) = URI.create("http://127.0.0.1:$port$path")

    internal class Socket(private val objectMapper: ObjectMapper) : WebSocket.Listener {
        lateinit var socket: WebSocket
        private val messages = LinkedBlockingQueue<JsonNode>()
        private val text = StringBuilder()

        override fun onOpen(webSocket: WebSocket) = webSocket.request(1)

        override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*> {
            text.append(data)
            if (last) {
                messages.offer(objectMapper.readTree(text.toString()))
                text.setLength(0)
            }
            webSocket.request(1)
            return CompletableFuture.completedFuture(null)
        }

        fun send(value: String) {
            socket.sendText(value, true).get(2, TimeUnit.SECONDS)
        }

        fun await(matches: (JsonNode) -> Boolean): JsonNode {
            val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
            while (true) {
                val remaining = deadline - System.nanoTime()
                val message = (if (remaining > 0) messages.poll(remaining, TimeUnit.NANOSECONDS) else null)
                    ?: throw AssertionError("Timed out waiting for a WebSocket message.")
                if (matches(message)) return message
            }
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = [ServletWebSecurityAutoConfiguration::class, UserDetailsServiceAutoConfiguration::class])
    class Application {
        @Bean
        fun callerFixtureModule(): ArcArtifactModule = CallerFixture()

        @Bean
        fun argumentSpyFilter(): QueryFilter = QueryFilter { context ->
            CallerFixture.filterSawKeys.add(context.request.arguments.keys.toSet())
            QueryResult.success<Any?>(context.correlationId)
        }

        @Bean
        fun authenticationHandler(): AuthenticationHandler = AuthenticationHandler { context ->
            when (context.header("Authorization")) {
                FULL -> AuthenticationResult.succeeded(principal("alice", "sub" to "authenticated-id", "preferred_username" to "pref"))
                PADDED -> AuthenticationResult.succeeded(principal("alice", "sub" to "  padded-id  "))
                NO_SUB -> AuthenticationResult.succeeded(principal("alice"))
                BLANK_SUB -> AuthenticationResult.succeeded(principal("alice", "sub" to "   "))
                REJECTED -> AuthenticationResult.failed(AuthenticationFailureReason.of("rejected"))
                else -> AuthenticationResult.ANONYMOUS
            }
        }

        private fun principal(name: String, vararg claims: Pair<String, String>) =
            ArcPrincipal(name, true, emptySet(), "must-never-be-used", claims.map { IdentityClaim(it.first, it.second) })
    }

    private companion object {
        const val FULL = "Bearer full"
        const val PADDED = "Bearer padded"
        const val NO_SUB = "Bearer no-sub"
        const val BLANK_SUB = "Bearer blank-sub"
        const val REJECTED = "Bearer rejected"
        const val HTTP_ROUTE = "/api/fixtures/caller-http"
        const val PROTECTED_ROUTE = "/api/fixtures/caller-protected"
        const val OBSERVABLE_ROUTE = "/api/fixtures/caller-observable"
        const val HUB_WS_ROUTE = "/.cratis/queries/ws"
        const val SSE_SUBSCRIBE_ROUTE = "/.cratis/queries/sse/subscribe"
    }
}

private const val OBSERVABLE_NAME = "io.cratis.arc.springboot.CallerFixture.observe"
private const val SSE_ROUTE = "/.cratis/queries/sse"

private fun initialSsePath(requestFields: String): String {
    val json = """{"queryId":"q","revision":1,"request":{$requestFields,"queryName":"$OBSERVABLE_NAME","transferMode":"full"}}"""
    return "$SSE_ROUTE?subscribe=${base64Url(json)}"
}

private class CallerFixture : ArcArtifactModule(
    emptyList(),
    listOf(
        CallerPerformer("http", "/api/fixtures/caller-http", observable = false),
        CallerPerformer("observe", "/api/fixtures/caller-observable", observable = true),
        CallerPerformer("protectedHttp", "/api/fixtures/caller-protected", observable = false, anonymous = false),
        CallerPerformer("observeMixed", null, observable = true, namespace = "mixed"),
        CallerPerformer("get", null, observable = false, namespace = "mixed")
    )
) {
    companion object {
        val invocations = AtomicInteger()
        val received = CopyOnWriteArrayList<String>()
        val argumentKeys = CopyOnWriteArrayList<Set<String>>()
        val filterSawKeys = CopyOnWriteArrayList<Set<String>>()
    }
}

private class CallerPerformer(
    name: String,
    path: String?,
    private val observable: Boolean,
    anonymous: Boolean = true,
    namespace: String = "fixtures",
    private val onPerform: (QueryContext) -> Unit = { context ->
        CallerFixture.invocations.incrementAndGet()
        CallerFixture.argumentKeys.add(context.request.arguments.keys.toSet())
    }
) : QueryPerformer {
    override val fullyQualifiedName = FullyQualifiedQueryName("io.cratis.arc.springboot.CallerFixture.$name")
    override val descriptor = QueryDescriptor(
        name,
        "io.cratis.arc.springboot.CallerFixture",
        "kotlin.String",
        parameters = listOf(
            ParameterDescriptor("count", TypeShapeDescriptor.value("kotlin.Int"), QueryParameterSource.CLIENT),
            ParameterDescriptor("callerId", TypeShapeDescriptor.value("kotlin.String"), QueryParameterSource.CALLER_IDENTITY_ID),
            ParameterDescriptor("callerName", TypeShapeDescriptor.value("kotlin.String"), QueryParameterSource.CALLER_IDENTITY_USER_NAME)
        ),
        routeOptions = RouteOptions(path),
        fullyQualifiedName = fullyQualifiedName.value,
        location = listOf(namespace),
        authorization = AuthorizationMetadata(anonymous, null, emptyList(), emptyList()),
        explicitPath = path,
        queryHttpMethod = if (observable) QueryHttpMethodType.GET else QueryHttpMethodType.AUTO,
        transport = if (observable) QueryTransportType.OBSERVABLE else QueryTransportType.REQUEST_RESPONSE,
        isEnumerable = observable
    )
    override val allowsAnonymous = anonymous
    override val supportsPaging = false

    override suspend fun perform(context: QueryContext): Any {
        onPerform(context)
        val id = QueryCallerIdentity.resolveOrThrow(context, "callerId", CallerIdentityPart.ID)
        val userName = QueryCallerIdentity.resolveOrThrow(context, "callerName", CallerIdentityPart.USER_NAME)
        val value = "$id|$userName"
        return if (observable) flowOf(listOf(Item(1, value))) else value
    }
}

@SpringBootTest(
    classes = [ArcObservableQueryNamingHostingTests.Application::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["cratis.arc.tenancy.resolvers=development", "cratis.arc.tenancy.fixed-tenant-id=caller-tenant"]
)
internal class ArcObservableQueryNamingHostingTests {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var objectMapper: ObjectMapper

    @Test
    fun `WebSocket hub accepts a snake-case subscribe frame with the application naming strategy`() {
        val answer = subscribe(authorization = "Bearer full", fields = """"arguments":{"count":"1"}""")

        assertEquals("QueryResult", answer.path("type").stringValue(), answer.toString())
        assertEquals(1L, answer.path("revision").longValue())
        assertEquals("authenticated-id|pref", answer.path("payload").path("data").path(0).path("value").stringValue())
    }

    @Test
    fun `WebSocket hub refuses an anonymous caller before decoding paging with the application naming strategy`() {
        val answer = subscribe(authorization = null, fields = """"page":{"bad":true},"page_size":"zzz"""")

        assertEquals("Unauthorized", answer.path("type").stringValue(), answer.toString())
    }

    private fun subscribe(authorization: String?, fields: String): JsonNode {
        val listener = ArcCallerIdentityHostingTests.Socket(objectMapper)
        val builder = HttpClient.newHttpClient().newWebSocketBuilder().connectTimeout(Duration.ofSeconds(5))
        if (authorization != null) builder.header("Authorization", authorization)
        listener.socket = builder.buildAsync(URI.create("ws://127.0.0.1:$port/.cratis/queries/ws"), listener).get(5, TimeUnit.SECONDS)
        try {
            listener.await { it.path("type").stringValue() == "Connected" }
            listener.send(
                """{"type":"Subscribe","query_id":"q","revision":1,"payload":{"query_name":"$NAMED_QUERY","transfer_mode":"full",$fields}}"""
            )
            return listener.await { it.path("query_id").stringValue() == "q" }
        } finally {
            runCatching { listener.socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(2, TimeUnit.SECONDS) }
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = [ServletWebSecurityAutoConfiguration::class, UserDetailsServiceAutoConfiguration::class])
    class Application {
        @Bean
        fun snakeCaseMapper(): JsonMapper = (ArcObjectMapper.create() as JsonMapper).rebuild()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .build()

        @Bean
        fun namedQueryModule(): ArcArtifactModule = object : ArcArtifactModule(
            emptyList(), listOf(CallerPerformer("observeNamed", "/api/fixtures/caller-named", observable = true, onPerform = {}))
        ) {}

        @Bean
        fun authenticationHandler(): AuthenticationHandler = AuthenticationHandler { context ->
            if (context.header("Authorization") == "Bearer full") {
                val claims = listOf(IdentityClaim("sub", "authenticated-id"), IdentityClaim("preferred_username", "pref"))
                AuthenticationResult.succeeded(ArcPrincipal("alice", true, emptySet(), "alice-id", claims))
            } else {
                AuthenticationResult.ANONYMOUS
            }
        }
    }

    private companion object {
        const val NAMED_QUERY = "io.cratis.arc.springboot.CallerFixture.observeNamed"
    }
}

/** A refusal that is already complete is written before any queue or connection admission can answer 503. */
@SpringBootTest(
    classes = [ArcCallerIdentityHostingTests.Application::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "cratis.arc.observable-queries.maximum-connections=1",
        "cratis.arc.observable-queries.single-request-subscribe=true",
        "cratis.arc.tenancy.resolvers=development",
        "cratis.arc.tenancy.fixed-tenant-id=caller-tenant"
    ]
)
internal class ArcCallerIdentitySaturatedHostingTests {
    @LocalServerPort
    var port: Int = 0

    private val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build()
    private val held = mutableListOf<HttpResponse<java.io.InputStream>>()

    @AfterEach
    fun cleanup() = held.forEach { runCatching { it.body().close() } }

    @Test
    fun `an anonymous caller is refused with 403 rather than 503 while the connections are full`() {
        held.add(
            http.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$SSE_ROUTE")).header("Accept", "text/event-stream")
                    .header("Authorization", "Bearer full").GET().build(),
                HttpResponse.BodyHandlers.ofInputStream()
            )
        )
        val sse = request("/api/fixtures/caller-observable", "text/event-stream")
        val initialSse = request(initialSsePath(""""page":{"bad":true}"""), "text/event-stream")
        val handshake = runCatching {
            http.newWebSocketBuilder()
                .buildAsync(URI.create("ws://127.0.0.1:$port/api/fixtures/caller-observable"), object : WebSocket.Listener {})
                .get(5, TimeUnit.SECONDS)
        }.exceptionOrNull()
        val rejected = generateSequence(handshake) { it.cause }.filterIsInstance<java.net.http.WebSocketHandshakeException>().first()

        assertEquals(403, sse.statusCode(), sse.body())
        assertEquals(403, initialSse.statusCode(), initialSse.body())
        assertEquals(403, rejected.response.statusCode())
    }

    private fun request(path: String, accept: String?): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
        if (accept != null) builder.header("Accept", accept)
        return http.send(builder.GET().build(), HttpResponse.BodyHandlers.ofString())
    }
}
