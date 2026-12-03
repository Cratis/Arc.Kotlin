// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot.localization

import io.cratis.arc.localization.UiLanguage
import jakarta.servlet.http.HttpServletRequest
import java.util.Locale
import kotlin.coroutines.CoroutineContext

/** Immutable UI language policy and application message catalogs. Publish as a Spring bean to opt in. */
public class ArcLocalization internal constructor(
    internal val policy: LanguagePolicy,
    internal val providers: List<LocalizationProvider>,
    private val catalogs: Map<String, Map<String, String>>
) {
    /** Gets the negotiated language for a localized MVC request, or `null` if it has not been localized. */
    public fun language(request: HttpServletRequest): String? = request.getAttribute(UI_LANGUAGE) as? String

    /** Looks up [id] for a negotiated or explicitly selected [language], with parent and default fallback. */
    public fun message(language: String?, id: String): String? {
        val best = policy.match(language) { catalogs[it]?.containsKey(id) == true } ?: policy.default
        return catalogs[best.lowercase(Locale.ROOT)]?.get(id)
    }

    /** Looks up [id] for an explicit coroutine context, including non-request work. */
    public fun message(context: CoroutineContext, id: String): String? = message(UiLanguage.get(context), id)

    /** Builds a policy and snapshots catalogs. Register catalogs before calling [build]. */
    public class Builder @JvmOverloads constructor(
        languages: List<String>,
        defaultLanguage: String,
        providers: List<LocalizationProvider> = listOf(LocalizationProvider.AcceptLanguage),
        aliases: Map<String, String> = emptyMap()
    ) {
        private val policy = LanguagePolicy(languages, defaultLanguage, aliases)
        private val providerOrder = providers.toList()
        private val catalogs = mutableMapOf<String, Map<String, String>>()
        private var built = false

        init {
            require(providerOrder.isNotEmpty() && providerOrder.distinct().size == providerOrder.size) {
                "UI language providers must be nonempty and distinct."
            }
        }

        /** Atomically registers named messages for [language]. Existing IDs cannot be replaced. */
        @Synchronized
        public fun addCatalog(language: String, messages: Map<String, String>): Builder = apply {
            check(!built) { "The localization builder is already built." }
            val canonical = requireNotNull(LanguageTags.canonicalBase(language)) { "Invalid catalog UI language: $language" }
            val key = canonical.lowercase(Locale.ROOT)
            val previous = catalogs[key].orEmpty()
            val additions = java.util.Map.copyOf(messages)
            require(additions.keys.none { it.isBlank() || it in previous }) { "Catalog message IDs must be nonblank and distinct." }
            catalogs[key] = previous + additions
        }

        /** Freezes the builder and returns the finished policy. */
        @Synchronized
        public fun build(): ArcLocalization {
            check(!built) { "The localization builder is already built." }
            built = true
            return ArcLocalization(policy, providerOrder, catalogs.toMap())
        }
    }
}
