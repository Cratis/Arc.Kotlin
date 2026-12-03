// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.results

import com.fasterxml.jackson.annotation.JsonInclude
import kotlin.math.abs

/** Immutable validation feedback carried by command and query results. */
public class ValidationResult constructor(
    /** Severity of this result. */
    public val severity: ValidationResultSeverity,
    /** Human-readable message safe to return to the caller. */
    public val message: String,
    members: List<String> = emptyList(),
    /** Optional application-defined state. */
    public val state: Any? = null,
    /** Open string reason code. Authored validation rules use `rule` by default. */
    public val reason: String = ValidationResultReasons.RULE,
    /** Optional detail associated with [reason]. */
    public val reasonDetail: String? = null,
    messageArguments: Map<String, Any?>?
) {
    /** Creates a finding without named message arguments. */
    @JvmOverloads
    public constructor(
        severity: ValidationResultSeverity,
        message: String,
        members: List<String> = emptyList(),
        state: Any? = null,
        reason: String = ValidationResultReasons.RULE,
        reasonDetail: String? = null
    ) : this(severity, message, members, state, reason, reasonDetail, null)

    /** Member names to which this result applies. */
    public val members: List<String> = java.util.List.copyOf(members)

    /** Named strings, booleans, or finite JSON numbers usable by a client formatter. */
    @get:JsonInclude(JsonInclude.Include.NON_EMPTY)
    public val messageArguments: Map<String, Any> = java.util.Map.copyOf(
        messageArguments.orEmpty().mapNotNull { (name, value) -> safeScalar(value)?.let { name to it } }.toMap()
    )

    /** Returns the same finding with a new, sanitized set of named message arguments. */
    public fun withMessageArguments(arguments: Map<String, Any?>?): ValidationResult =
        if (arguments.isNullOrEmpty() && messageArguments.isEmpty()) this
        else ValidationResult(severity, message, members, state, reason, reasonDetail, arguments)

    public companion object {
        /** Creates informational feedback that does not reject an operation. */
        @JvmStatic
        @JvmOverloads
        public fun information(
            message: String,
            members: List<String> = emptyList(),
            state: Any? = null,
            reason: String = ValidationResultReasons.RULE,
            reasonDetail: String? = null
        ): ValidationResult =
            ValidationResult(ValidationResultSeverity.Information, message, members, state, reason, reasonDetail)

        /** Creates a warning that does not reject an operation unless the allowed severity says it does. */
        @JvmStatic
        @JvmOverloads
        public fun warning(
            message: String,
            members: List<String> = emptyList(),
            state: Any? = null,
            reason: String = ValidationResultReasons.RULE,
            reasonDetail: String? = null
        ): ValidationResult =
            ValidationResult(ValidationResultSeverity.Warning, message, members, state, reason, reasonDetail)

        /** Creates an error that rejects an operation. */
        @JvmStatic
        @JvmOverloads
        public fun error(
            message: String,
            members: List<String> = emptyList(),
            state: Any? = null,
            reason: String = ValidationResultReasons.RULE,
            reasonDetail: String? = null
        ): ValidationResult =
            ValidationResult(ValidationResultSeverity.Error, message, members, state, reason, reasonDetail)
    }
}

private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L

private fun safeScalar(value: Any?): Any? = when (value) {
    is String, is Boolean, is Byte, is Short, is Int -> value
    is Long -> value.takeIf { it in -MAX_SAFE_INTEGER..MAX_SAFE_INTEGER }
    is Float -> value.takeIf { safeNumber(it.toDouble()) }
    is Double -> value.takeIf(::safeNumber)
    else -> null
}

private fun safeNumber(value: Double): Boolean = value.isFinite() &&
    (value % 1.0 != 0.0 || abs(value) <= MAX_SAFE_INTEGER.toDouble())
