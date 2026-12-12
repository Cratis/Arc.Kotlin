// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

/**
 * A rehearsal the application declares, with its availability preset.
 *
 * Requests that run in it get the [grants] audiences on top of what the caller really holds, and the [suspends] parts
 * are suspended for them.
 */
public data class RehearsalDefinition @JvmOverloads constructor(
    /** The name of the rehearsal. */
    public val name: RehearsalName,
    /** What the rehearsal is for. */
    public val description: String = "",
    /** The audiences the preset grants. */
    public val grants: List<String> = emptyList(),
    /** The module, feature, slice or part paths (`/`-separated) the preset suspends. */
    public val suspends: List<String> = emptyList(),
    /** How the rehearsal relates to Chronicle. */
    public val chronicle: RehearsalChronicleSettings = RehearsalChronicleSettings.DEFAULT
)
