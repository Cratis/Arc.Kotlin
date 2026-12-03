// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot.localization

import java.util.Locale

internal class LanguagePolicy(languages: List<String>, defaultLanguage: String, aliases: Map<String, String>) {
    private val supported = languages.associate { tag ->
        val canonical = requireNotNull(LanguageTags.canonicalBase(tag)) { "Invalid supported UI language: $tag" }
        canonical.lowercase(Locale.ROOT) to canonical
    }
    private val aliasTargets = aliases.entries.associate { (source, target) ->
        aliasBase(source) to aliasBase(target)
    }
    private val defaultKey = aliasBase(defaultLanguage)
    val default = requireNotNull(supported[defaultKey]) { "Default UI language must be supported." }

    init {
        require(supported.size == languages.size) { "Supported UI languages must be distinct." }
        require(aliasTargets.size == aliases.size) { "UI language aliases must be distinct." }
        // Check exact edges and the language-alias edges that can be selected with a suffix.
        aliasTargets.keys.forEach { resolveAlias(it) }
        aliasTargets.keys.filterNot { '-' in it }.forEach { resolveAlias("$it-xcycle") }
    }

    fun match(tag: String?, eligible: (String) -> Boolean = { true }): String? =
        tag?.let(LanguageTags::base)?.let { matchBase(it, eligible) }

    fun matchBase(base: String, eligible: (String) -> Boolean): String? {
        fun exact(key: String): String? = supported[key]?.takeIf { eligible(key) }
        exact(base)?.let { return it }
        val aliased = resolveAlias(base)
        var candidate = aliased
        while (candidate.isNotEmpty()) {
            exact(candidate)?.let { return it }
            candidate = candidate.substringBeforeLast('-', "")
            if (candidate.substringAfterLast('-').length == 1) candidate = candidate.substringBeforeLast('-', "")
        }
        return supported.entries.singleOrNull { (key, _) -> key.startsWith("$aliased-") && eligible(key) }?.value
    }

    fun firstEligible(eligible: (String) -> Boolean): String? =
        default.takeIf { eligible(defaultKey) } ?: supported.entries.firstOrNull { eligible(it.key) }?.value

    fun resolveAlias(base: String): String {
        var candidate = base
        val visited = mutableSetOf<String>()
        while (true) {
            val language = candidate.substringBefore('-')
            val exact = aliasTargets[candidate]
            val key = if (exact != null) candidate else language
            val next = exact ?: aliasTargets[language]?.let { it + candidate.removePrefix(language) } ?: return candidate
            require(visited.add(key)) { "UI language aliases must be cycle-free." }
            candidate = next
        }
    }

    private fun aliasBase(tag: String): String =
        requireNotNull(LanguageTags.canonicalBase(tag)) { "Invalid UI base language: $tag" }.lowercase(Locale.ROOT)
}
