// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.authorization

import io.cratis.arc.identity.IdentityClaim
import java.util.Collections
import java.util.LinkedHashSet

/**
 * Immutable identity information supplied explicitly for a command execution.
 *
 * When someone acts on behalf of another user, such as a support person in an AuthProxy on-behalf session, the principal
 * is the represented user, whose roles and claims authorize the work, and [actor] is who acts. The actor's roles never
 * authorize anything.
 */
public class ArcPrincipal @JvmOverloads constructor(
    /** Name supplied by the host identity system, when available. */
    public val name: String? = null,
    /** Whether the identity has been authenticated. */
    @get:JvmName("isAuthenticated")
    public val isAuthenticated: Boolean = false,
    roles: Set<String> = emptySet(),
    /** Stable identity identifier. */
    public val id: String = name ?: UNKNOWN_IDENTITY,
    claims: List<IdentityClaim> = emptyList(),
    /** Authentication mechanism captured by the host, when it can be determined safely. */
    public val authenticationScheme: String? = null
) {
    /** The identity acting on behalf of this one, or `null` when the principal acts for itself. */
    public var actor: ArcPrincipal? = null
        private set

    /** Creates a principal that [actor] acts on behalf of. */
    public constructor(
        name: String?,
        isAuthenticated: Boolean,
        roles: Set<String>,
        id: String,
        claims: List<IdentityClaim>,
        authenticationScheme: String?,
        actor: ArcPrincipal?
    ) : this(name, isAuthenticated, roles, id, claims, authenticationScheme) {
        this.actor = actor
    }

    /** Whether another identity, the [actor], acts on behalf of this one. */
    @get:JvmName("isActedOnBehalfOf")
    public val isActedOnBehalfOf: Boolean get() = actor != null

    /** Non-reserved roles assigned to this identity, preserving the host's order. */
    @OptIn(InternalArcAuthorizationApi::class)
    public val roles: Set<String> = Collections.unmodifiableSet(roles.filterNotTo(LinkedHashSet(), ReservedRoleNames::isReserved))

    /** Claims supplied by the host identity system, preserving their order. */
    public val claims: List<IdentityClaim> = Collections.unmodifiableList(ArrayList(claims))

    /** Returns whether the identity belongs to [role]. */
    public fun isInRole(role: String): Boolean = roles.contains(role)

    /** This principal with [actor] acting on its behalf, or acting for itself when [actor] is `null`. */
    public fun withActor(actor: ArcPrincipal?): ArcPrincipal =
        ArcPrincipal(name, isAuthenticated, roles, id, claims, authenticationScheme, actor)

    public companion object {
        private const val UNKNOWN_IDENTITY = "unknown"

        /** Creates an unauthenticated identity. */
        @JvmStatic
        public fun anonymous(): ArcPrincipal = ArcPrincipal()
    }
}
