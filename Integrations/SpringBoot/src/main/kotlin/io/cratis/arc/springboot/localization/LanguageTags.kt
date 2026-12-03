// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot.localization

import java.util.IllformedLocaleException
import java.util.Locale

internal object LanguageTags {
    // Capture the original spelling boundaries: Locale would apply implicit aliases and discard extlangs.
    private val syntax = Regex(
        "([a-z]{2,3}(?:-[a-z]{3}){0,3}|[a-z]{4,8})(-[a-z]{4})?(-(?:[a-z]{2}|[0-9]{3}))?" +
            "((?:-(?:[a-z0-9]{5,8}|[0-9][a-z0-9]{3}))*)((?:-[a-wy-z0-9](?:-[a-z0-9]{2,8})+)*)" +
            "(?:-x(?:-[a-z0-9]{1,8})+)?"
    )

    fun base(tag: String): String? = parse(tag)?.groupValues?.subList(1, 5)?.joinToString("")

    fun canonicalBase(tag: String): String? {
        val parts = parse(tag)?.groupValues ?: return null
        val (language, script, region, variants) = parts.subList(1, 5)
        if (language.length + script.length + region.length + variants.length != tag.length) return null
        val canonicalScript = if (script.isEmpty()) script else "-${script[1].uppercaseChar()}${script.substring(2)}"
        return language + canonicalScript + region.uppercase(Locale.ROOT) + variants
    }

    private fun parse(tag: String): MatchResult? {
        if (tag.length !in 2..35) return null
        if (tag.count { it == '-' } >= 8) return null
        if (tag.any { it.code > 127 }) return null
        val match = syntax.matchEntire(tag.lowercase(Locale.ROOT)) ?: return null
        val variants = match.groupValues[4].split('-').filter(String::isNotEmpty)
        val singletons = match.groupValues[5].split('-').filter { it.length == 1 }
        if (variants.distinct().size != variants.size || singletons.distinct().size != singletons.size) return null
        return try {
            Locale.Builder().setLanguageTag(tag)
            match
        } catch (_: IllformedLocaleException) {
            null
        }
    }
}
