// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.localization

import java.util.Locale
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.coroutineContext

/** UI language of the current operation, independent of formatting and the JVM default locale. */
public object UiLanguage {
    /** Gets the explicit UI language in [context], or `null` when no language was set. */
    @JvmStatic
    public fun get(context: CoroutineContext): String? = context[Language]?.tag

    /** Gets the UI language of the current coroutine, including across dispatcher changes. */
    public suspend fun current(): String? = get(coroutineContext)

    /** Derives a context with [tag], or clears the language with `null` or an empty string. */
    @JvmStatic
    @JvmOverloads
    public fun withLanguage(tag: String?, context: CoroutineContext = EmptyCoroutineContext): CoroutineContext {
        val language = tag?.takeUnless(String::isEmpty)
        if (language != null) Locale.Builder().setLanguageTag(language)
        return context + Language(language)
    }

    /** Carries the admitting host's opt-in into framework operations, separately from the UI language. */
    @InternalArcLocalizationApi
    @JvmSynthetic
    public fun forLocalizedRequest(tag: String): CoroutineContext = withLanguage(tag) + FrameworkDescriptors

    /** Whether the admitting host opted in to framework localization descriptors. */
    @InternalArcLocalizationApi
    @JvmSynthetic
    public suspend fun frameworkDescriptorsEnabled(): Boolean = coroutineContext[DescriptorKey] != null

    private class Language(val tag: String?) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Language>
    }

    private object FrameworkDescriptors : AbstractCoroutineContextElement(DescriptorKey)

    private object DescriptorKey : CoroutineContext.Key<FrameworkDescriptors>
}
