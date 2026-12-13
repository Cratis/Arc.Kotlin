// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

import io.cratis.arc.switching.AvailabilityOverridePermission

/**
 * How far callers may override availability inside a rehearsal, and who may: the callers that pass the [gates] get the
 * [permission]. Outside Development, production always runs as declared.
 */
public data class RehearsalOverrides @JvmOverloads constructor(
    /** How far availability may be overridden. */
    public val permission: AvailabilityOverridePermission = AvailabilityOverridePermission.None,
    /** Who may override it. */
    public val gates: RehearsalGates = RehearsalGates.NONE
) {
    public companion object {
        /** No overrides inside the rehearsal. */
        @JvmField
        public val NONE: RehearsalOverrides = RehearsalOverrides()
    }
}
