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

    // Private fields with function accessors keep these out of the serialized manifest contract.
    private val normalizedRoleNames: List<String> = java.util.List.copyOf(
        this.roles.flatMap { it.split(',') }.map(String::trim).filter(String::isNotEmpty)
    )

    @OptIn(InternalArcAuthorizationApi::class)
    private val reservedRoleName: String? = normalizedRoleNames.firstOrNull(ReservedRoleNames::isReserved)

    internal fun normalizedRoles(): List<String> = normalizedRoleNames

    internal fun reservedRole(): String? = reservedRoleName

    internal fun validateRoleRequirements(operationName: String) {
        require(reservedRoleName == null) { "'$operationName' cannot require the reserved role '$reservedRoleName'." }
    }
}
