// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

/** The outcome of resolving the rehearsal of a request: a [context] to run in, or a [refusal]. */
public class RehearsalResolution private constructor(
    /** The context the request runs in, or `null` when it was refused. */
    public val context: RehearsalContext?,
    /** Why the request was refused, or `null` when it was accepted. */
    public val refusal: RehearsalRefusal?,
    /** The rehearsal the request asked for, as sent. */
    public val requestedRehearsal: String?,
    /** Whether overrides were sent that the request may not apply, and were dropped. */
    @get:JvmName("isOverridesDropped")
    public val overridesDropped: Boolean
) {
    /** Whether the request may continue. */
    @get:JvmName("isAccepted")
    public val isAccepted: Boolean get() = context != null

    override fun toString(): String =
        if (context != null) "Accepted(${context.name ?: "production"})" else "Refused($refusal, $requestedRehearsal)"

    public companion object {
        /** The request runs in [context]. */
        @JvmStatic
        @JvmOverloads
        public fun accepted(context: RehearsalContext, overridesDropped: Boolean = false): RehearsalResolution =
            RehearsalResolution(context, null, context.name?.value(), overridesDropped)

        /** The request asked for [requestedRehearsal] and is refused for [refusal]. */
        @JvmStatic
        public fun refused(refusal: RehearsalRefusal, requestedRehearsal: String?): RehearsalResolution =
            RehearsalResolution(null, refusal, requestedRehearsal, false)
    }
}
