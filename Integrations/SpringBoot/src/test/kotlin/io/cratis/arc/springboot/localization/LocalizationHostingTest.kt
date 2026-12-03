// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot.localization

import io.cratis.arc.artifacts.ArcArtifactModule
import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.commands.CommandContext
import io.cratis.arc.commands.CommandHandler
import io.cratis.arc.commands.ServiceResolver
import io.cratis.arc.localization.UiLanguage
import io.cratis.arc.metadata.AuthorizationMetadata
import io.cratis.arc.metadata.CommandDescriptor
import io.cratis.arc.metadata.ParameterDescriptor
import io.cratis.arc.metadata.QueryDescriptor
import io.cratis.arc.metadata.TypeShapeDescriptor
import io.cratis.arc.queries.FullyQualifiedQueryName
import io.cratis.arc.queries.QueryArgumentException
import io.cratis.arc.queries.QueryArgumentResolver
import io.cratis.arc.queries.QueryContext
import io.cratis.arc.queries.QueryExecutionOptions
import io.cratis.arc.queries.QueryPipeline
import io.cratis.arc.queries.QueryRequest
import io.cratis.arc.queries.QueryTransportType
import io.cratis.arc.results.CommandResult
import io.cratis.arc.results.ValidationResult
import jakarta.validation.constraints.NotBlank
import io.cratis.arc.queries.QueryPerformer
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
import org.springframework.context.annotation.Bean
import org.springframework.http.MediaType
import tools.jackson.databind.json.JsonMapper

@SpringBootTest(
    classes = [LocalizationHostApplication::class, LocalizedHostConfiguration::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["cratis.arc.observable-queries.connection-timeout=2s"]
)
internal class LocalizationHostingTest : LocalizationHostingContract(true) {
    @Test
    fun `request languages stay isolated across concurrent suspended queries`() {
        val requests = (1..16).map { index ->
            val language = if (index % 2 == 0) "en" else "fr"
            language to query(language)
        }
        requests.forEach { (language, pending) ->
            val response = pending.get(10, TimeUnit.SECONDS)
            assertEquals(200, response.statusCode())
            assertEquals(language, response.headers().firstValue("Content-Language").orElseThrow())
            assertEquals(language, JsonMapper.builder().build().readTree(response.body()).get("data").asString())
        }
    }

    @Test
    fun `SSE hub negotiates its language on the handshake without an Accept header`() {
        val response = client.sendAsync(
            request("/.cratis/queries/sse?_cratisUiCulture=fr", "en").GET().build(), HttpResponse.BodyHandlers.ofInputStream()
        ).get(10, TimeUnit.SECONDS)
        response.body().use {
            assertEquals(200, response.statusCode())
            assertEquals("fr", response.headers().firstValue("Content-Language").orElseThrow())
        }
    }

    @ParameterizedTest
    @CsvSource("0, application/json, en, en:fr", "0.5, text/event-stream, fr, fr:absent")
    fun `direct query only applies the handshake hint when it streams`(
        quality: String,
        mediaType: String,
        language: String,
        data: String,
    ) {
        val response = client.sendAsync(
            request("/api/observed-language?_cratisUiCulture=fr&waitForFirstResult=true", "en")
                .header("Accept", "text/event-stream;q=$quality").GET().build(),
            HttpResponse.BodyHandlers.ofString(),
        ).get(10, TimeUnit.SECONDS)
        assertEquals(200, response.statusCode())
        assertEquals(mediaType, MediaType.parseMediaType(response.headers().firstValue("Content-Type").orElseThrow()).let {
            "${it.type}/${it.subtype}"
        })
        assertEquals(language, response.headers().firstValue("Content-Language").orElseThrow())
        val body = if (mediaType == "text/event-stream") {
            response.body().lineSequence().first { it.startsWith("data: ") }.removePrefix("data: ")
        } else response.body()
        assertEquals(data, JsonMapper.builder().build().readTree(body).get("data").asString())
    }

    @Test
    fun `WebSocket hub includes localized headers on the upgrade response`() {
        Socket("localhost", port).use { socket ->
            socket.soTimeout = 5_000
            val nonce = Base64.getEncoder().encodeToString(ByteArray(16))
            val message = listOf(
                "GET /.cratis/queries/ws?_cratisUiCulture=fr HTTP/1.1",
                "Host: localhost:$port", "Upgrade: websocket", "Connection: Upgrade",
                "Sec-WebSocket-Version: 13", "Sec-WebSocket-Key: $nonce", "Accept-Language: en", "", ""
            ).joinToString("\r\n")
            socket.getOutputStream().apply { write(message.toByteArray(Charsets.US_ASCII)); flush() }
            val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            assertEquals("101", reader.readLine().split(' ')[1])
            val headers = generateSequence(reader::readLine).takeWhile(String::isNotEmpty).associate { line ->
                line.substringBefore(':').lowercase() to line.substringAfter(':').trim()
            }
            assertEquals("fr", headers["content-language"])
            assertEquals("Accept-Language", headers["vary"])
        }
    }

}

@SpringBootTest(classes = [LocalizationHostApplication::class], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
internal class UnconfiguredLocalizationHostingTest : LocalizationHostingContract(false)

internal abstract class LocalizationHostingContract(private val localized: Boolean) {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var pipeline: QueryPipeline

    protected val client: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()

    @Test
    fun `malformed paging uses the existing English envelope with opt-in descriptors`() {
        val response = query("fr", "?page=-1").get(10, TimeUnit.SECONDS)
        assertEquals(400, response.statusCode())
        val headers = response.headers()
        val finding = JsonMapper.builder().build().readTree(response.body()).get("validationResults")[0]
        assertEquals("The request is malformed.", finding.get("message").asString())
        if (localized) {
            assertEquals("fr", headers.firstValue("Content-Language").orElseThrow())
            assertEquals("Accept-Language", headers.firstValue("Vary").orElseThrow())
            assertEquals("rule", finding.get("reason").asString())
            assertEquals("Arc.PageMin", finding.get("reasonDetail").asString())
            assertEquals(0, finding.get("messageArguments").get("min").asInt())
        } else {
            assertFalse(headers.firstValue("Content-Language").isPresent)
            assertFalse(headers.allValues("Vary").any { it.contains("Accept-Language", ignoreCase = true) })
            assertEquals("malformedRequest", finding.get("reason").asString())
            assertFalse(finding.hasNonNull("reasonDetail"))
            assertFalse(finding.has("messageArguments"))
        }
    }

    @Test
    fun `query argument findings are localized only on opted-in requests`() {
        val response = query("fr", "?sample=invalid").get(10, TimeUnit.SECONDS)
        val finding = JsonMapper.builder().build().readTree(response.body()).get("validationResults")[0]
        assertEquals(400, response.statusCode())
        assertEquals(if (localized) "malformedRequest" else "rule", finding.get("reason").asString())
        assertEquals(localized, finding.hasNonNull("reasonDetail"))
        assertEquals(localized, finding.has("messageArguments"))
    }

    @Test
    fun `missing generated query arguments have a required descriptor on localized hosts`() {
        val response = query("fr", "?sample=required").get(10, TimeUnit.SECONDS)
        val finding = JsonMapper.builder().build().readTree(response.body()).get("validationResults")[0]
        assertEquals(400, response.statusCode())
        assertEquals("rule", finding.get("reason").asString())
        assertEquals(if (localized) "Required" else null, finding.get("reasonDetail")?.stringValue())
        assertEquals(if (localized) "name" else null, finding.get("messageArguments")?.get("field")?.stringValue())
    }

    @Test
    fun `command body and required field failures retain fallback messages and localize only on opted-in hosts`() {
        val malformed = command("null")
        assertEquals("malformedRequest", malformed.get("reason").asString())
        assertEquals(if (localized) "Arc.CommandBody" else null, malformed.get("reasonDetail")?.stringValue())
        val required = command("""{"name":""}""")
        assertEquals("rule", required.get("reason").asString())
        assertEquals("An example name is required.", required.get("message").asString())
        assertEquals(if (localized) "Required" else null, required.get("reasonDetail")?.stringValue())
        assertEquals(if (localized) "name" else null, required.get("messageArguments")?.get("field")?.stringValue())
    }

    @Test
    fun `authored message arguments reach the wire even when the host is not localized`() {
        val finding = command("""{"name":"example"}""")
        assertEquals("Example.Name", finding.get("reasonDetail").asString())
        val arguments = finding.get("messageArguments")
        assertEquals(setOf("min", "strict"), arguments.propertyNames().toSet())
        assertEquals(2, arguments.get("min").asInt())
        assertEquals(true, arguments.get("strict").asBoolean())
    }

    private fun command(body: String): tools.jackson.databind.JsonNode {
        val response = client.send(
            request("/api/localization-example", "fr").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
            HttpResponse.BodyHandlers.ofString()
        )
        assertEquals(400, response.statusCode())
        assertEquals(if (localized) "fr" else null, response.headers().firstValue("Content-Language").orElse(null))
        return JsonMapper.builder().build().readTree(response.body()).get("validationResults")[0]
    }

    @Test
    fun `explicit coroutine language does not enable framework descriptors by itself`() = runBlocking {
        withContext(UiLanguage.withLanguage("fr")) {
            val query = QueryRequest(FullyQualifiedQueryName("Tests.UiLanguage.language"), mapOf("sample" to "invalid"))
            val resolver = object : ServiceResolver {
                override fun <T : Any> resolve(type: Class<T>): T? = null
            }
            val options = QueryExecutionOptions(UUID.randomUUID(), ArcPrincipal.anonymous(), resolver)
            val finding = pipeline.perform(query, options).validationResults.single()
            assertEquals("rule", finding.reason)
            assertEquals(null, finding.reasonDetail)
            assertEquals(emptyMap<String, Any>(), finding.messageArguments)
        }
    }

    protected fun query(language: String, query: String = ""): CompletableFuture<HttpResponse<String>> = client.sendAsync(
        request("/api/ui-language$query", language).GET().build(), HttpResponse.BodyHandlers.ofString()
    )

    protected fun request(path: String, language: String): HttpRequest.Builder =
        HttpRequest.newBuilder(URI("http://localhost:$port$path")).timeout(Duration.ofSeconds(8)).header("Accept-Language", language)
}

@SpringBootConfiguration
@EnableAutoConfiguration(exclude = [ServletWebSecurityAutoConfiguration::class, UserDetailsServiceAutoConfiguration::class])
internal class LocalizationHostApplication {
    @Bean
    fun localizationArtifacts(): ArcArtifactModule = object : ArcArtifactModule(listOf(ExampleHandler()), listOf(LanguageQuery(), ObservedLanguage())) {}

    data class ExampleCommand(@field:NotBlank(message = "An example name is required.") val name: String)

    private class ExampleHandler : CommandHandler {
        override val commandType = ExampleCommand::class.java
        override val metadata = CommandDescriptor(
            "localizationExample", commandType.name, location = emptyList(), authorization = AuthorizationMetadata(allowAnonymous = true)
        )

        override suspend fun invoke(context: CommandContext): Any? = CommandResult.invalid(
            context.correlationId,
            listOf(ValidationResult.error(
                "English fallback", reasonDetail = "Example.Name"
            ).withMessageArguments(mapOf("min" to 2, "strict" to true, "discard" to listOf("not a scalar"))))
        )
    }

    private class ObservedLanguage : QueryPerformer {
        override val descriptor = QueryDescriptor(
            "observedLanguage", "Tests.UiLanguage", "kotlin.String",
            parameters = listOf(ParameterDescriptor("_cratisUiCulture", "kotlin.String", isNullable = true)),
            authorization = AuthorizationMetadata(allowAnonymous = true),
            explicitPath = "/api/observed-language",
            transport = QueryTransportType.OBSERVABLE,
        )
        override val fullyQualifiedName = FullyQualifiedQueryName(descriptor.fullyQualifiedName)

        override suspend fun perform(context: QueryContext): Flow<String> =
            flowOf("${UiLanguage.current()}:${context.request.arguments["_cratisUiCulture"] ?: "absent"}")
    }

    private class LanguageQuery : QueryPerformer {
        override val descriptor = QueryDescriptor(
            "language", "Tests.UiLanguage", TypeShapeDescriptor.value("kotlin.String"),
            parameters = listOf(ParameterDescriptor("sample", "kotlin.String", isNullable = true)),
            authorization = AuthorizationMetadata(allowAnonymous = true), explicitPath = "/api/ui-language"
        )
        override val fullyQualifiedName = FullyQualifiedQueryName(descriptor.fullyQualifiedName)

        override suspend fun perform(context: QueryContext): String = withContext(Dispatchers.Default) {
            delay(10)
            when (context.request.arguments["sample"]) {
                "required" -> QueryArgumentResolver.required(context.request.arguments, "name")
                "invalid" -> throw QueryArgumentException("sample", "Invalid sample.")
            }
            UiLanguage.current().orEmpty()
        }
    }
}

@org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods = false)
internal class LocalizedHostConfiguration {
    @Bean
    fun localization(): ArcLocalization = ArcLocalization.Builder(listOf("en", "fr"), "en").build()
}
