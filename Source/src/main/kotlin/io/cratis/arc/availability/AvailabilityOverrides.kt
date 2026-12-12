// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

import com.fasterxml.jackson.annotation.JsonIgnore
import io.cratis.arc.switching.AvailabilityOverridePermission

/** What a caller switches for its own requests: audiences and part paths, on and off. Off wins over on. */
public data class AvailabilityOverrides @JvmOverloads constructor(
    public val enabledAudiences: List<String> = emptyList(),
    public val disabledAudiences: List<String> = emptyList(),
    public val enabledPaths: List<String> = emptyList(),
    public val disabledPaths: List<String> = emptyList()
) {
    /** Whether nothing is switched. */
    @get:JvmName("isEmpty")
    @get:JsonIgnore
    public val isEmpty: Boolean
        get() = enabledAudiences.isEmpty() && disabledAudiences.isEmpty() && enabledPaths.isEmpty() && disabledPaths.isEmpty()

    /** What remains when [permission] applies: everything for `widen`, only what is switched off for `narrow`, nothing for `none`. */
    public fun permittedBy(permission: AvailabilityOverridePermission): AvailabilityOverrides = when (permission) {
        AvailabilityOverridePermission.Widen -> this
        AvailabilityOverridePermission.Narrow -> copy(enabledAudiences = emptyList(), enabledPaths = emptyList())
        AvailabilityOverridePermission.None -> NONE
    }

    /** The same overrides, trimmed, de-duplicated and sorted (ordinal). */
    public fun normalized(): AvailabilityOverrides =
        AvailabilityOverrides(clean(enabledAudiences), clean(disabledAudiences), clean(enabledPaths), clean(disabledPaths))

    public companion object {
        /** Nothing switched. */
        @JvmField
        public val NONE: AvailabilityOverrides = AvailabilityOverrides()

        private fun clean(values: List<String>): List<String> = values.map(String::trim).filter(String::isNotEmpty).distinct().sorted()
    }
}
