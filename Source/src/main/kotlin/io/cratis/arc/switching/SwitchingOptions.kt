// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.switching

import kotlin.jvm.internal.DefaultConstructorMarker

/**
 * What the application lets a caller switch outside Development. Everything is off by default.
 *
 * Who may select a rehearsal, and override availability inside it, is declared on the rehearsal itself. Behind AuthProxy,
 * the operator lock of AuthProxy must be open as well; both locks have to be open for a selection.
 */
public data class SwitchingOptions @JvmOverloads constructor(
    /** Whether a caller may select another tenant than its own. */
    public val allowTenantSwitching: Boolean = false,
    /** Whether a caller may select a rehearsal. This is the application lock for rehearsal selection. */
    public val allowRehearsalSwitching: Boolean = false,
    /**
     * Roles of which, outside Development, a caller must hold one to select a rehearsal, after the lock and the rehearsal's
     * gates allowed it. They only narrow: they never open a rehearsal the gates refuse. Entries are trimmed and blank entries
     * dropped; none left adds no requirement.
     */
    @Deprecated("Declare who may select a rehearsal on the rehearsal (availability/authorize)")
    public val rehearsalRoles: List<String> = emptyList(),
    /** Grants nothing; overrides are declared on the rehearsal. Reported at startup when not `none`. */
    @Deprecated("Declare who may select a rehearsal on the rehearsal (availability/authorize)")
    public val overridePermission: AvailabilityOverridePermission = AvailabilityOverridePermission.None,
    /** Grants nothing; overrides are declared on the rehearsal. Reported at startup when not empty. */
    @Deprecated("Declare who may select a rehearsal on the rehearsal (availability/authorize)")
    public val overrideRoles: List<String> = emptyList()
) {
    init {
        // A restriction that cannot be read is not dropped: a null role, which only Java can pass, fails here.
        @Suppress("DEPRECATION")
        val roles: List<String?> = rehearsalRoles
        // Element-wise, since contains(null) throws on immutable lists such as List.of.
        require(roles.none { it == null }) { "rehearsalRoles cannot hold a null role." }
    }

    /**
     * Keeps Kotlin callers compiled against 7.17 to 7.24 linking: they call the default-argument constructor of the two
     * switches, where bit 0 of [defaults] means [allowTenantSwitching] was omitted and bit 1 [allowRehearsalSwitching].
     */
    @Deprecated("Binary compatibility only", level = DeprecationLevel.HIDDEN)
    @Suppress("UNUSED_PARAMETER")
    public constructor(
        allowTenantSwitching: Boolean,
        allowRehearsalSwitching: Boolean,
        defaults: Int,
        marker: DefaultConstructorMarker?
    ) : this(
        allowTenantSwitching && defaults and TENANT_OMITTED == 0,
        allowRehearsalSwitching && defaults and REHEARSAL_OMITTED == 0
    )

    /** Whether the rehearsal confirmation endpoint is offered: rehearsal switching is allowed. */
    @get:JvmName("isSelectionOffered")
    public val isSelectionOffered: Boolean
        get() = allowRehearsalSwitching

    /** Keeps the copy of 7.17 to 7.24 linking for compiled callers; source uses the generated copy. */
    @Deprecated("Binary compatibility only", level = DeprecationLevel.HIDDEN)
    @Suppress("DEPRECATION")
    public fun copy(
        allowTenantSwitching: Boolean = this.allowTenantSwitching,
        allowRehearsalSwitching: Boolean = this.allowRehearsalSwitching
    ): SwitchingOptions =
        SwitchingOptions(allowTenantSwitching, allowRehearsalSwitching, rehearsalRoles, overridePermission, overrideRoles)

    public companion object {
        /** Nothing can be switched. */
        @JvmField
        public val NONE: SwitchingOptions = SwitchingOptions()

        private const val TENANT_OMITTED = 1
        private const val REHEARSAL_OMITTED = 2
    }
}

/** The configured rehearsal roles, trimmed, blank entries dropped. Empty adds no requirement. */
@Suppress("DEPRECATION")
internal val SwitchingOptions.requiredRehearsalRoles: List<String>
    get() = rehearsalRoles.map(String::trim).filter(String::isNotEmpty)
