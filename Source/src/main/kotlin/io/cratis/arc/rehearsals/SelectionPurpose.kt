// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

/** Why AuthProxy asks which rehearsals a caller may select, so only real changes are audited. */
public enum class SelectionPurpose(
    /** The value of the `purpose` query parameter. */
    public val wireName: String
) {
    /** The caller selects a rehearsal now. */
    Select("select"),

    /** AuthProxy revalidates a selection it made earlier. */
    Revalidate("revalidate");

    public companion object {
        /** The purpose written as [value], exactly, or `null`. */
        @JvmStatic
        public fun fromWire(value: String?): SelectionPurpose? = entries.firstOrNull { it.wireName == value }
    }
}
