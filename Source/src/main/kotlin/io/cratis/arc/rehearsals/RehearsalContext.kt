// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

import io.cratis.arc.switching.AvailabilityOverridePermission

/** The rehearsal a request runs in, the availability overrides it carries, and how far it may apply them. */
public data class RehearsalContext @JvmOverloads constructor(
    /** The rehearsal, or `null` for production. */
    public val rehearsal: RehearsalDefinition? = null,
    /** The availability overrides as sent (`v1.<manifestVersion>.<bits>`), or `null` for none. */
    public val availabilityOverrides: String? = null,
    /** How far the overrides may change availability. */
    public val overridePermission: AvailabilityOverridePermission = AvailabilityOverridePermission.None,
    /** Why the context is trusted. */
    public val trust: RehearsalTrust = RehearsalTrust.Default
) {
    /** The name of the rehearsal, or `null` for production. */
    public val name: RehearsalName? get() = rehearsal?.name

    /** Whether the request runs in production. */
    @get:JvmName("isProduction")
    public val isProduction: Boolean get() = rehearsal == null

    /** Whether the request runs in anything else than production without overrides. */
    @get:JvmName("isNonDefault")
    public val isNonDefault: Boolean
        get() = rehearsal != null || (availabilityOverrides != null && overridePermission != AvailabilityOverridePermission.None)

    public companion object {
        /** A request that runs in production with no overrides. */
        @JvmField
        public val PRODUCTION: RehearsalContext = RehearsalContext()
    }
}
