// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot.localization

import java.net.URLDecoder

internal object LocalizationRequestValues {
    private const val MAX_QUERY_BYTES = 8192
    private const val CULTURE_COOKIE_NAME = ".AspNetCore.Culture"
    private val cultureValue = Regex("c=([^=|\"]*)\\|uic=([^=|\"]*)")

    fun query(rawQuery: String?): Map<String, List<String>> {
        if (rawQuery == null || !isSupportedQuery(rawQuery)) return emptyMap()
        return try {
            rawQuery.split('&').map { parameter ->
                decode(parameter.substringBefore('=')).lowercase() to decode(parameter.substringAfter('=', ""))
            }.groupBy({ it.first }, { it.second })
        } catch (_: IllegalArgumentException) {
            emptyMap()
        }
    }

    fun cultureCookie(lines: List<String>): String? {
        val matches = lines.asSequence().flatMap { it.splitToSequence(';', ',') }.filter(::isCultureCookie)
        val value = matches.take(2).toList().singleOrNull()?.substringAfter('=')?.trim() ?: return null
        val decoded = decodeCookie(value) ?: return null
        val (culture, ui) = cultureValue.matchEntire(decoded)?.destructured ?: return null
        return ui.ifEmpty { culture }
    }

    private fun isSupportedQuery(value: String): Boolean =
        value.length <= MAX_QUERY_BYTES && ';' !in value && value.toByteArray(Charsets.UTF_8).size <= MAX_QUERY_BYTES

    private fun isCultureCookie(part: String): Boolean =
        '=' in part && part.substringBefore('=').trim().equals(CULTURE_COOKIE_NAME, ignoreCase = true)

    private fun decodeCookie(value: String): String? = try {
        decode(value.removeSurrounding("\"").replace("+", "%2B"))
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun decode(value: String): String = URLDecoder.decode(value, Charsets.UTF_8)
}
