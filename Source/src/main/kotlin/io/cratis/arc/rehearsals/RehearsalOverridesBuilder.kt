// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

import io.cratis.arc.availability.AvailabilityExpression

/** Declares who may override availability inside a rehearsal; every gate must hold, and so must the policy. */
public class RehearsalOverridesBuilder internal constructor() {
    private val gates = RehearsalGatesBuilder()

    /** Callers holding any of the [audiences], with their production audiences, may override availability. */
    public fun availableFor(vararg audiences: String): RehearsalOverridesBuilder = apply { gates.availableFor(audiences) }

    /** Callers for whom the availability [expression] holds, with their production audiences, may override availability. */
    public fun available(expression: AvailabilityExpression): RehearsalOverridesBuilder = apply { gates.available(expression) }

    /** Callers must satisfy the authorization [policy] (an Arc authorization policy name) to override availability. */
    public fun authorize(policy: String): RehearsalOverridesBuilder = apply { gates.authorize(policy) }

    internal fun build(): RehearsalGates = gates.build()
}
