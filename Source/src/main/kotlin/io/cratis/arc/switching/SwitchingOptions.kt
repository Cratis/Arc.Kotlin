// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.switching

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
    public val allowRehearsalSwitching: Boolean = false
) {
    /** Whether the rehearsal confirmation endpoint is offered: rehearsal switching is allowed. */
    @get:JvmName("isSelectionOffered")
    public val isSelectionOffered: Boolean
        get() = allowRehearsalSwitching

    public companion object {
        /** Nothing can be switched. */
        @JvmField
        public val NONE: SwitchingOptions = SwitchingOptions()
    }
}
