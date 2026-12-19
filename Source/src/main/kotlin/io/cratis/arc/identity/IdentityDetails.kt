// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.identity

/**
 * Details and authorization decision returned by an [IdentityDetailsProvider].
 *
 * Display [roles] are not part of the data class components or equality. The generated `copy` copies only
 * [isUserAuthorized] and [details]; use the three-argument constructor to carry display roles forward.
 */
public data class IdentityDetails<T : Any>(
    /** Whether the authenticated user is authorized to use the application. */
    @get:JvmName("isUserAuthorized")
    public val isUserAuthorized: Boolean,
    /** Application-specific identity details. */
    public val details: T
) {
    /** Additional roles for the client identity projection only, never for authorization. */
    public var roles: List<String> = emptyList()
        private set

    /** Creates identity details with optional display [roles]. Null role entries are ignored. */
    public constructor(isUserAuthorized: Boolean, details: T, roles: List<String?>?) : this(isUserAuthorized, details) {
        this.roles = java.util.List.copyOf(roles.orEmpty().filterNotNull())
    }
}
