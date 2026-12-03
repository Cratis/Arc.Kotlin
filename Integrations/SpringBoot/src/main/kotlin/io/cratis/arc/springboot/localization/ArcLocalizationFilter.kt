// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot.localization

import io.cratis.arc.localization.InternalArcLocalizationApi
import io.cratis.arc.localization.UiLanguage
import io.cratis.arc.springboot.OBSERVABLE_QUERY_SSE_ROUTE
import io.cratis.arc.springboot.OBSERVABLE_QUERY_SSE_SUBSCRIBE_ROUTE
import io.cratis.arc.springboot.OBSERVABLE_QUERY_SSE_UNSUBSCRIBE_ROUTE
import jakarta.servlet.Filter
import jakarta.servlet.FilterChain
import jakarta.servlet.ServletRequest
import jakarta.servlet.ServletResponse
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.util.Collections
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import org.springframework.http.MediaType

internal const val UI_LANGUAGE = "io.cratis.arc.uiLanguage"
private const val HANDSHAKE_HINT = "_cratisUiCulture"
private const val LOCALIZED_STREAM = "io.cratis.arc.localizedStream"
private const val QUERY_PROVIDER = "io.cratis.arc.queryLocalization"

internal fun HttpServletRequest.isLocalized(): Boolean = getAttribute(UI_LANGUAGE) is String

@OptIn(InternalArcLocalizationApi::class)
internal fun HttpServletRequest.localizationContext(): CoroutineContext =
    (getAttribute(UI_LANGUAGE) as? String)?.let(UiLanguage::forLocalizedRequest) ?: EmptyCoroutineContext

internal fun HttpServletRequest.usesQueryLocalization(): Boolean = getAttribute(QUERY_PROVIDER) == true

internal fun HttpServletRequest.argumentParameters(): Map<String, List<String>> = parameterMap
    .mapValues { (_, value) -> value.toList() }
    .filterLocalizationParameters(getAttribute(LOCALIZED_STREAM) == true, usesQueryLocalization())

internal fun Map<String, List<String>>.filterLocalizationParameters(
    stream: Boolean,
    queryProvider: Boolean
): Map<String, List<String>> = if (!stream && !queryProvider) this else filterKeys { name ->
    !(stream && name.equals(HANDSHAKE_HINT, true) || queryProvider && name.equals("ui-culture", true))
}

internal class ArcLocalizationFilter(private val localization: ArcLocalization) : Filter {
    override fun doFilter(request: ServletRequest, response: ServletResponse, chain: FilterChain) {
        val httpRequest = request as HttpServletRequest
        val stream = isHandshake(httpRequest)
        val language = localization.language(httpRequest) ?: selectLanguage(httpRequest, stream)
        httpRequest.setAttribute(UI_LANGUAGE, language)
        if (stream) httpRequest.setAttribute(LOCALIZED_STREAM, true)
        if (LocalizationProvider.QueryString in localization.providers) httpRequest.setAttribute(QUERY_PROVIDER, true)
        val localizedResponse = LocalizedResponse(response as HttpServletResponse, language, localization.providers)
        chain.doFilter(request, localizedResponse)
    }

    private fun selectLanguage(request: HttpServletRequest, stream: Boolean): String {
        val policy = localization.policy
        val query = if (stream || LocalizationProvider.QueryString in localization.providers) LocalizationRequestValues.query(request.queryString) else emptyMap()
        if (stream) policy.match(query[HANDSHAKE_HINT.lowercase()]?.singleOrNull())?.let { return it }
        var fallback = policy.default
        for (provider in localization.providers) {
            val match = when (provider) {
                LocalizationProvider.AcceptLanguage -> LanguagePreferences(policy, headers(request, "Accept-Language")).let {
                    fallback = it.fallback
                    it.match()
                }
                LocalizationProvider.QueryString -> policy.match(query["ui-culture"]?.singleOrNull())
                LocalizationProvider.Cookie -> policy.match(LocalizationRequestValues.cultureCookie(headers(request, "Cookie")))
            }
            if (match != null) return match
        }
        return fallback
    }

    private fun isHandshake(request: HttpServletRequest): Boolean {
        if (request.method != "GET") return false
        return when (request.requestURI.removePrefix(request.contextPath).lowercase()) {
            OBSERVABLE_QUERY_SSE_SUBSCRIBE_ROUTE, OBSERVABLE_QUERY_SSE_UNSUBSCRIBE_ROUTE -> false
            OBSERVABLE_QUERY_SSE_ROUTE -> true
            else -> isWebSocket(request) || acceptsSse(request)
        }
    }

    private fun isWebSocket(request: HttpServletRequest): Boolean =
        headers(request, "Upgrade").any { it.equals("websocket", ignoreCase = true) } &&
            headers(request, "Connection").any { line -> line.split(',').any { it.trim().equals("upgrade", ignoreCase = true) } }

    private fun acceptsSse(request: HttpServletRequest): Boolean = headers(request, "Accept").any { line ->
        line.split(',').any { item ->
            val type = runCatching { MediaType.parseMediaType(item.trim()) }.getOrNull()
            type?.type == "text" && type.subtype == "event-stream" &&
                (type.getParameter("q")?.let { LanguagePreferences.quality("q=$it") > 0 } ?: true)
        }
    }

    private fun headers(request: HttpServletRequest, name: String): List<String> = Collections.list(request.getHeaders(name))
}
