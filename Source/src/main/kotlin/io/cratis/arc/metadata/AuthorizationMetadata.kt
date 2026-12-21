// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.metadata

import io.cratis.arc.authorization.InternalArcAuthorizationApi
import io.cratis.arc.authorization.ReservedRoleNames

/** Immutable authorization metadata emitted for an Arc artifact. */
public class AuthorizationMetadata @JvmOverloads constructor(
    public val allowAnonymous: Boolean = false,
    public val policy: String? = null,
    roles: List<String> = emptyList(),
    schemes: List<String> = emptyList()
) {
    public val roles: List<String> = java.util.List.copyOf(roles)
    public val schemes: List<String> = java.util.List.copyOf(schemes)

    internal val normalizedRoles: List<String> = java.util.List.copyOf(
        this.roles.flatMap { it.split(',') }.map(String::trim).filter(String::isNotEmpty)
    )

    @OptIn(InternalArcAuthorizationApi::class)
    internal val reservedRole: String? = normalizedRoles.firstOrNull(ReservedRoleNames::isReserved)

    internal fun validateRoleRequirements(operationName: String) {
        require(reservedRole == null) { "'$operationName' cannot require the reserved role '$reservedRole'." }
    }
}
