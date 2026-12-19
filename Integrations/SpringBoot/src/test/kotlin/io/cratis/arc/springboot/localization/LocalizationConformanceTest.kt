// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot.localization

import io.cratis.arc.springboot.OBSERVABLE_QUERY_SSE_ROUTE
import io.cratis.arc.springboot.OBSERVABLE_QUERY_SSE_SUBSCRIBE_ROUTE
import io.cratis.arc.springboot.OBSERVABLE_QUERY_WS_ROUTE
import java.net.URLEncoder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

internal class LocalizationConformanceTest {
    @ParameterizedTest
    @ValueSource(strings = ["duplicate", "unsupported-default", "invalid-base", "alias-cycle", "suffix-cycle", "empty-provider-list"])
    fun `rejects invalid language configurations before handling requests`(problem: String) {
        assertThrows<IllegalArgumentException> {
            when (problem) {
                "duplicate" -> ArcLocalization.Builder(listOf("en", "EN"), "en")
                "unsupported-default" -> ArcLocalization.Builder(listOf("en"), "fr")
                "invalid-base" -> ArcLocalization.Builder(listOf("en-x-demo"), "en-x-demo")
                "alias-cycle" -> ArcLocalization.Builder(listOf("en"), "en", aliases = mapOf("fr" to "de", "de" to "fr"))
                "suffix-cycle" -> ArcLocalization.Builder(listOf("en"), "en", aliases = mapOf("fr" to "fr-CA"))
                "empty-provider-list" -> ArcLocalization.Builder(listOf("en"), "en", emptyList())
                else -> error("Unknown fixture: $problem")
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = [OBSERVABLE_QUERY_SSE_ROUTE, "$OBSERVABLE_QUERY_SSE_ROUTE;v=1", "/.cratis;v=1/queries/%73se"])
    fun `SSE hub paths use stream language hints without an Accept header`(path: String) {
        val policy = ArcLocalization.Builder(listOf("en", "nb-NO"), "en").build()
        val request = MockHttpServletRequest("GET", path).apply {
            queryString = "_cratisUiCulture=nb"
            addHeader("Accept-Language", "en")
        }
        val response = MockHttpServletResponse()

        ArcLocalizationFilter(policy).doFilter(request, response) { _, _ -> }

        assertEquals("nb-NO", response.getHeader("Content-Language"))
    }

    @TestFactory
    fun `shared localization policy vectors`(): List<DynamicTest> {
        val mapper = JsonMapper.builder().build()
        val cases = listOf(
            "01-concrete-tags.json", "02-accept-language.json", "03-stream-hints.json", "04-cookies.json", "05-response-headers.json"
        ).flatMap { name ->
            checkNotNull(javaClass.getResourceAsStream("/localization/v1/$name")).use { mapper.readTree(it).toList() }
        }
        assertFalse(cases.isEmpty())
        assertEquals(95, cases.size)
        assertEquals(95, cases.map { it.get("id").asString() }.distinct().size)
        assertEquals(
            mapOf("tag" to 27, "accept-language" to 35, "stream" to 19, "cookie" to 8, "response-headers" to 6),
            cases.groupingBy { it.get("category").asString() }.eachCount()
        )
        return cases.map { vector -> DynamicTest.dynamicTest(vector.get("id").asString()) { runVector(vector) } }
    }

    private fun runVector(vector: JsonNode) {
        val aliases = vector.get("aliases")?.properties()?.associate { it.key to it.value.asString() }.orEmpty()
        val providers = vector.get("providers")?.toList()?.map { LocalizationProvider.valueOf(it.asString()) }
            ?: listOf(LocalizationProvider.AcceptLanguage)
        val policy = ArcLocalization.Builder(
            vector.get("languages").toList().map(JsonNode::asString), vector.get("default").asString(), providers, aliases
        ).build()
        val expected = vector.get("expect").asString()
        if (vector.get("category").asString() == "tag") {
            assertEquals(expected, policy.policy.match(vector.get("tag").asString()) ?: policy.policy.default)
            return
        }
        val request = vectorRequest(vector)
        val response = MockHttpServletResponse()
        vector.get("initialHeaders")?.properties()?.forEach { (name, value) -> response.setHeader(name, value.asString()) }
        var invocations = 0
        ArcLocalizationFilter(policy).doFilter(request, response) { _, localized ->
            invocations++
            assertEquals(expected, policy.language(request))
            assertEquals(expected, (localized as jakarta.servlet.http.HttpServletResponse).getHeader("Content-Language"))
            if (vector.get("transport")?.text() in setOf("sse", "sse-hub", "ws")) {
                assertFalse(request.argumentParameters().containsKey("_cratisUiCulture"))
            }
            localized.status = 400
        }
        assertEquals(1, invocations)
        assertEquals(400, response.status)
        assertEquals(expected, response.getHeader("Content-Language"))
        vector.get("expectHeaders")?.properties()?.forEach { (name, value) ->
            assertEquals(value.takeUnless(JsonNode::isNull)?.asString(), response.getHeader(name), name)
        }
    }

    private fun vectorRequest(vector: JsonNode): MockHttpServletRequest = MockHttpServletRequest("GET", "/api/example").apply {
        val hints = vector.get("hints")?.toList()?.map(JsonNode::asString) ?: listOfNotNull(vector.get("legacyHint")?.text())
        val query = listOfNotNull(vector.get("query")?.text()?.let { "ui-culture=${encode(it)}" }) +
            hints.map { "_cratisUiCulture=${encode(it)}" }
        if (query.isNotEmpty()) queryString = query.joinToString("&")
        if (hints.isNotEmpty()) addParameter("_cratisUiCulture", *hints.toTypedArray())
        when (vector.get("transport")?.text()) {
            "sse" -> addHeader("Accept", "text/event-stream")
            "sse-hub" -> requestURI = OBSERVABLE_QUERY_SSE_ROUTE
            "sse-control", "sse-control-get" -> {
                requestURI = OBSERVABLE_QUERY_SSE_SUBSCRIBE_ROUTE
                if (vector.get("transport").text() == "sse-control") method = "POST"
                addHeader("Accept", "text/event-stream")
            }
            "ws" -> {
                requestURI = OBSERVABLE_QUERY_WS_ROUTE
                addHeader("Upgrade", "websocket")
                addHeader("Connection", "Upgrade")
            }
            "upgrade-header-only" -> addHeader("Upgrade", "websocket")
        }
        val header = vector.get("header")?.text()
        header?.let { addHeader("Accept-Language", it.padEnd(vector.get("padHeaderToBytes")?.asInt() ?: it.length)) }
        vector.get("cookieHeader")?.text()?.let { addHeader("Cookie", it) }
        vector.get("cookie")?.text()?.let { addHeader("Cookie", ".AspNetCore.Culture=$it") }
    }

    private fun JsonNode.text(): String? = takeUnless(JsonNode::isNull)?.asString()

    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8)
}
