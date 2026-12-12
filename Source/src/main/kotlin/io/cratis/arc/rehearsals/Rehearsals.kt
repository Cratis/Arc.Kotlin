// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

import java.util.Locale

/** The rehearsals the application declares. Throws [DuplicateRehearsal] when two have the same name without regard to case. */
public class Rehearsals(definitions: Collection<RehearsalDefinition>) {
    private val byName: Map<String, RehearsalDefinition>

    init {
        val names = LinkedHashMap<String, RehearsalDefinition>()
        for (definition in definitions) {
            if (names.putIfAbsent(definition.name.physicalName, definition) != null) throw DuplicateRehearsal(definition.name)
        }
        byName = names
    }

    /** Every declared rehearsal, ordered by name (ordinal). */
    public val all: List<RehearsalDefinition> = byName.values.sortedBy { it.name.value() }

    /** Whether no rehearsal is declared. */
    @get:JvmName("isEmpty")
    public val isEmpty: Boolean get() = byName.isEmpty()

    /** The rehearsal named [name] without regard to case, or `null` when it is not declared. */
    public fun find(name: String?): RehearsalDefinition? = name?.let { byName[it.lowercase(Locale.ROOT)] }

    public companion object {
        /** No rehearsals: every request runs in production. */
        @JvmField
        public val NONE: Rehearsals = Rehearsals(emptyList())

        /** The given rehearsals. */
        @JvmStatic
        public fun of(vararg definitions: RehearsalDefinition): Rehearsals = Rehearsals(definitions.toList())
    }
}
