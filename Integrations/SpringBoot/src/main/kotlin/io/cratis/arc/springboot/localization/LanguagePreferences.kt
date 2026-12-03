// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot.localization

internal class LanguagePreferences(private val policy: LanguagePolicy, lines: List<String>) {
    private val ranges = parse(lines)
    private val first = policy.firstEligible(::isEligible)
    val fallback: String = first ?: policy.default

    fun match(): String? {
        for (range in ranges) {
            if (range.weight == 0) break
            if (range.tag == "*") return first
            policy.matchBase(range.tag, ::isEligible)?.let { return it }
        }
        return null
    }

    private fun parse(lines: List<String>): List<Preference> {
        var bytes = (lines.size - 1).coerceAtLeast(0)
        for (line in lines) {
            bytes += line.toByteArray(Charsets.UTF_8).size
            if (bytes > 8192) return emptyList()
        }
        val entries = mutableMapOf<String, Preference>()
        lines.joinToString(",").split(',', limit = 33).take(32).forEachIndexed { index, entry ->
            val written = entry.substringBefore(';').trim(' ', '\t')
            val tag = if (written == "*") written else LanguageTags.base(written) ?: return@forEachIndexed
            val weight = if (';' in entry) quality(entry.substringAfter(';').trim(' ', '\t')) else 1000
            if (weight > (entries[tag]?.weight ?: -1)) {
                entries[tag] = Preference(tag, policy.resolveAlias(tag), weight, index)
            }
        }
        return entries.values.sortedWith(compareByDescending<Preference> { it.weight }.thenBy { it.index })
    }

    private fun isEligible(tag: String): Boolean {
        var positive = -1
        var excluded = -1
        for (range in ranges) {
            val rank = maxOf(2 * prefixLength(range.tag, tag) + 1, 2 * prefixLength(range.alias, tag))
            if (range.weight == 0) excluded = maxOf(excluded, rank) else positive = maxOf(positive, rank)
        }
        return excluded < 0 || positive > excluded
    }

    private fun prefixLength(prefix: String, tag: String): Int = when {
        prefix == "*" -> 0
        tag == prefix || tag.startsWith("$prefix-") -> prefix.length
        else -> -1
    }

    private data class Preference(val tag: String, val alias: String, val weight: Int, val index: Int)

    companion object {
        private val qualitySyntax = Regex("[qQ]=(0(?:\\.[0-9]{0,3})?|1(?:\\.0{0,3})?)")

        fun quality(parameter: String): Int {
            val value = qualitySyntax.matchEntire(parameter)?.groupValues?.get(1) ?: return -1
            return if (value.startsWith('1')) 1000 else value.substringAfter('.', "").padEnd(3, '0').toInt()
        }
    }
}
