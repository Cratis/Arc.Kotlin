// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot.localization

import jakarta.servlet.http.HttpServletResponse
import jakarta.servlet.http.HttpServletResponseWrapper
import java.util.Locale

internal class LocalizedResponse(
    response: HttpServletResponse,
    private val language: String,
    providers: List<LocalizationProvider>
) : HttpServletResponseWrapper(response) {
    private val privateCache = LocalizationProvider.Cookie in providers
    private val variesOn = buildList {
        if (LocalizationProvider.AcceptLanguage in providers) add("Accept-Language")
        if (privateCache) add("Cookie")
    }

    init {
        applyHeaders()
    }

    override fun setHeader(name: String, value: String?) {
        when {
            name.equals("Content-Language", true) -> Unit
            privateCache && name.equals("Cache-Control", true) -> Unit
            variesOn.isNotEmpty() && name.equals("Vary", true) -> super.setHeader(name, mergeVary(listOfNotNull(value)))
            else -> super.setHeader(name, value)
        }
    }

    override fun addHeader(name: String, value: String?) {
        when {
            name.equals("Content-Language", true) -> Unit
            privateCache && name.equals("Cache-Control", true) -> Unit
            variesOn.isNotEmpty() && name.equals("Vary", true) -> super.setHeader(name, mergeVary(getHeaders(name) + listOfNotNull(value)))
            else -> super.addHeader(name, value)
        }
    }

    override fun setLocale(locale: Locale?) {
        super.setLocale(locale)
        super.setHeader("Content-Language", language)
    }

    override fun reset() {
        super.reset()
        applyHeaders()
    }

    private fun applyHeaders() {
        super.setHeader("Content-Language", language)
        if (variesOn.isNotEmpty()) super.setHeader("Vary", mergeVary(getHeaders("Vary")))
        if (privateCache) super.setHeader("Cache-Control", "no-store, private")
    }

    private fun mergeVary(lines: Collection<String>): String {
        val tokens = lines.flatMap { line -> line.split(',').map(String::trim) }
        if ("*" in tokens) return "*"
        val missing = variesOn.filterNot { header -> tokens.any { it.equals(header, true) } }
        return (lines.filterNot(String::isBlank) + missing).joinToString(", ")
    }
}
