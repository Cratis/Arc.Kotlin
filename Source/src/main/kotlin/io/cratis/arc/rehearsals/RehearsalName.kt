// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

import io.cratis.fundamentals.concepts.ConceptAs
import java.util.Locale

/**
 * The name of a rehearsal: a stage inside the production deployment that a request can run in.
 *
 * A name starts with a letter, holds letters, digits and dashes, and is at most 32 characters long. `Production` and
 * `Main` are reserved in any casing. Names are unique without regard to case; absent means production.
 */
public class RehearsalName(private val rawValue: String) : ConceptAs<String> {
    init {
        if (!isValid(rawValue)) throw InvalidRehearsalName(rawValue)
    }

    override fun value(): String = rawValue

    /** The lowercase form used in physical names, such as database and collection suffixes. */
    public val physicalName: String get() = rawValue.lowercase(Locale.ROOT)

    /** Whether [other] names this rehearsal, without regard to case. */
    public fun matches(other: String?): Boolean = rawValue.equals(other, ignoreCase = true)

    override fun equals(other: Any?): Boolean = other is RehearsalName && matches(other.rawValue)

    override fun hashCode(): Int = physicalName.hashCode()

    override fun toString(): String = rawValue

    public companion object {
        /** The names no rehearsal may have. */
        @JvmField
        public val RESERVED: List<String> = listOf("Production", "Main")

        private val pattern = Regex("^[A-Za-z][A-Za-z0-9-]{0,31}$")

        /** Whether [value] is a valid rehearsal name. */
        @JvmStatic
        public fun isValid(value: String?): Boolean =
            value != null && pattern.matches(value) && RESERVED.none { it.equals(value, ignoreCase = true) }

        /** The rehearsal name [value]; throws [InvalidRehearsalName] when it is not valid. */
        @JvmStatic
        public fun of(value: String): RehearsalName = RehearsalName(value)
    }
}
