// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.authorization

/** Role names that Arc does not grant or accept as requirements. */
@InternalArcAuthorizationApi
public object ReservedRoleNames {
    /** Returns whether [name] is reserved, ignoring surrounding whitespace. */
    @JvmStatic
    public fun isReserved(name: String?): Boolean = when (name?.trim()) {
        "*", "**" -> true
        else -> false
    }
}
