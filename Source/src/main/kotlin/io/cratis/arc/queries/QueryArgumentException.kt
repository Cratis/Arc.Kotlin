// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.queries

import io.cratis.arc.localization.InternalArcLocalizationApi
import io.cratis.arc.localization.UiLanguage
import io.cratis.arc.results.ValidationResult
import io.cratis.arc.results.ValidationResultReasons

/** Deterministic client-input failure raised while binding a generated query argument. */
public class QueryArgumentException internal constructor(
    public val argumentName: String,
    message: String,
    internal val isMissing: Boolean
) : IllegalArgumentException(message) {
    /** Creates an invalid-argument failure for the named query parameter. */
    public constructor(argumentName: String, message: String) : this(argumentName, message, false)
}

@OptIn(InternalArcLocalizationApi::class)
internal suspend fun QueryArgumentException.finding(): ValidationResult {
    val localized = UiLanguage.frameworkDescriptorsEnabled()
    return ValidationResult.error(
        requireNotNull(message),
        listOf(argumentName),
        reason = if (localized && !isMissing) ValidationResultReasons.MALFORMED_REQUEST else ValidationResultReasons.RULE,
        reasonDetail = if (localized) {
            if (isMissing) "Required" else "Arc.ArgumentType"
        } else null
    ).withMessageArguments(if (localized) mapOf("field" to argumentName) else null)
}
