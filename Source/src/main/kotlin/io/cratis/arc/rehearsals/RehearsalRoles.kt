// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

import io.cratis.arc.authorization.ArcPrincipal
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext

/**
 * The deprecated rehearsal roles a host found the caller of the current request to hold, kept apart from the principal.
 *
 * A host that resolves roles only when asked (a servlet container, `isUserInRole`) asks about the rehearsal roles here
 * instead of on the principal, so the principal, and every rehearsal gate, tenant and override decision made on it, stays
 * as it is without the setting. The narrowing check reads this element only for the principal instance it was captured
 * for. For any other principal, the check uses that principal's own roles.
 */
@Deprecated("Declare who may select a rehearsal on the rehearsal (availability/authorize)")
@Suppress("DEPRECATION") // The key names its own class.
public class RehearsalRoleEvidence private constructor(
    heldRoles: Collection<String>,
    private val principal: ArcPrincipal?
) : AbstractCoroutineContextElement(Key) {
    /** Unbound evidence is retained for compatibility and does not participate in the narrowing check. */
    public constructor(heldRoles: Collection<String>) : this(heldRoles, null)

    /** The roles the host found for this [principal] instance. */
    public constructor(principal: ArcPrincipal, heldRoles: Collection<String>) : this(heldRoles, principal)

    /** The rehearsal roles the caller holds. */
    public val heldRoles: Set<String> = heldRoles.toSet()

    internal fun rolesFor(principal: ArcPrincipal): Set<String>? = heldRoles.takeIf { this.principal === principal }

    /** The key of the element in a coroutine context. */
    public companion object Key : CoroutineContext.Key<RehearsalRoleEvidence>
}

/**
 * Whether [principal] holds one of the deprecated rehearsal [roles]; no roles adds no requirement. Matching
 * [RehearsalRoleEvidence] takes precedence over the principal's own roles.
 */
@Suppress("DEPRECATION")
internal suspend fun holdsAnyRole(principal: ArcPrincipal, roles: List<String>): Boolean {
    if (roles.isEmpty()) return true
    val heldRoles = currentCoroutineContext()[RehearsalRoleEvidence]?.rolesFor(principal) ?: return roles.any(principal::isInRole)
    return roles.any(heldRoles::contains)
}
