// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot.localization

import io.cratis.arc.localization.InternalArcLocalizationApi
import io.cratis.arc.localization.UiLanguage
import io.cratis.arc.springboot.OBSERVABLE_QUERY_SSE_ROUTE
import io.cratis.arc.springboot.OBSERVABLE_QUERY_SSE_SUBSCRIBE_ROUTE
import io.cratis.arc.springboot.OBSERVABLE_QUERY_SSE_UNSUBSCRIBE_ROUTE
import io.cratis.arc.springboot.acceptsSse
import io.cratis.arc.springboot.springLookupPath
import jakarta.servlet.Filter
import jakarta.servlet.FilterChain
import jakarta.servlet.ServletRequest
import jakarta.servlet.ServletResponse
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.util.Collections
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import org.springframework.web.util.ServletRequestPathUtils
import org.springframework.web.util.pattern.PathPatternParser

internal const val UI_LANGUAGE = "io.cratis.arc.uiLanguage"
private const val HANDSHAKE_HINT = "_cratisUiCulture"
private const val LOCALIZED_STREAM = "io.cratis.arc.localizedStream"
private const val QUERY_PROVIDER = "io.cratis.arc.queryLocalization"
private val sseConnectPath = PathPatternParser.defaultInstance.parse(OBSERVABLE_QUERY_SSE_ROUTE)
private val sseSubscribePath = PathPatternParser.defaultInstance.parse(OBSERVABLE_QUERY_SSE_SUBSCRIBE_ROUTE)
private val sseUnsubscribePath = PathPatternParser.defaultInstance.parse(OBSERVABLE_QUERY_SSE_UNSUBSCRIBE_ROUTE)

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
        if (!request.method.equals("GET", ignoreCase = true)) return false
        val path = try {
            ServletRequestPathUtils.parse(request).pathWithinApplication()
        } catch (_: IllegalArgumentException) {
            // Leave rejection of invalid paths to authentication or MVC.
            return false
        }
        val lookupPath = path.springLookupPath().lowercase()
        return when {
            lookupPath == OBSERVABLE_QUERY_SSE_SUBSCRIBE_ROUTE || sseSubscribePath.matches(path) -> false
            lookupPath == OBSERVABLE_QUERY_SSE_UNSUBSCRIBE_ROUTE || sseUnsubscribePath.matches(path) -> false
            lookupPath == OBSERVABLE_QUERY_SSE_ROUTE || sseConnectPath.matches(path) -> true
            else -> isWebSocket(request) || request.acceptsSse()
        }
    }

    private fun isWebSocket(request: HttpServletRequest): Boolean =
        headers(request, "Upgrade").any { it.equals("websocket", ignoreCase = true) } &&
            headers(request, "Connection").any { line -> line.split(',').any { it.trim().equals("upgrade", ignoreCase = true) } }

    private fun headers(request: HttpServletRequest, name: String): List<String> = Collections.list(request.getHeaders(name))
}
