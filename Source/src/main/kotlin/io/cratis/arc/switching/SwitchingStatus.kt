// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.switching

/**
 * What a caller can switch, as `GET /.cratis/me` reports it in `switching`.
 *
 * [tenant], [rehearsal] and [user] are `selectable`, `fixed` or `not-allowed`; [overrides] is the override permission.
 */
public data class SwitchingStatus(
    public val tenant: String,
    public val rehearsal: String,
    public val user: String,
    public val overrides: String
) {
    public companion object {
        /** The switch can be used. */
        public const val SELECTABLE: String = "selectable"

        /** The switch does not exist on this host. */
        public const val FIXED: String = "fixed"

        /** The switch exists, but the caller may not use it. */
        public const val NOT_ALLOWED: String = "not-allowed"
    }
}
