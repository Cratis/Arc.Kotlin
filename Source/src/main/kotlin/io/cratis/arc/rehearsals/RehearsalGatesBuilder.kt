// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

import io.cratis.arc.availability.AvailabilityExpression

/** Collects the availability gates and the policy of a rehearsal or of its overrides. */
internal class RehearsalGatesBuilder {
    private val availability = ArrayList<AvailabilityExpression>()
    private var policy: String? = null

    fun availableFor(audiences: Array<out String>) {
        val names = audiences.map(String::trim).filter(String::isNotEmpty)
        require(names.isNotEmpty()) { "A rehearsal must be available for at least one audience." }
        availability += AvailabilityExpression.availableFor(*names.toTypedArray())
    }

    fun available(expression: AvailabilityExpression) {
        availability += expression
    }

    fun authorize(name: String) {
        require(name.isNotBlank()) { "The name of a rehearsal's authorization policy cannot be blank." }
        policy = name.trim()
    }

    fun build(): RehearsalGates = if (availability.isEmpty() && policy == null) RehearsalGates.NONE else RehearsalGates(availability.toList(), policy)
}
