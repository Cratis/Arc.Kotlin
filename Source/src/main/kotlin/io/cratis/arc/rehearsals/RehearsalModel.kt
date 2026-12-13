// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

/** A declared rehearsal as `GET /.cratis/rehearsals` lists it, with whether the caller may select it. */
public data class RehearsalModel(
    public val name: String,
    public val description: String,
    public val grants: List<String>,
    public val suspends: List<String>,
    /** Whether the caller may select it: `selectable`, `not-available` or `forbidden`. */
    public val access: String
) {
    public companion object {
        /** The model of [definition], as [access] decides it for the caller. */
        @JvmStatic
        public fun from(definition: RehearsalDefinition, access: RehearsalAccess): RehearsalModel =
            RehearsalModel(definition.name.value(), definition.description, definition.grants, definition.suspends, access.wireName)
    }
}
