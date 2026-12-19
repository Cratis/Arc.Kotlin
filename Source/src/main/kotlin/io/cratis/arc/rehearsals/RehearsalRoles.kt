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
 * as it is without the setting. When the element is in the coroutine context the narrowing check reads only it; without
 * it the principal's own roles are checked.
 */
@Deprecated("Declare who may select a rehearsal on the rehearsal (availability/authorize)")
@Suppress("DEPRECATION") // The key names its own class.
public class RehearsalRoleEvidence(heldRoles: Collection<String>) : AbstractCoroutineContextElement(Key) {
    /** The rehearsal roles the caller holds. */
    public val heldRoles: Set<String> = heldRoles.toSet()

    /** The key of the element in a coroutine context. */
    public companion object Key : CoroutineContext.Key<RehearsalRoleEvidence>
}

/**
 * Whether the caller holds one of the deprecated rehearsal [roles]; no roles adds no requirement. The host's
 * [RehearsalRoleEvidence] decides when present, otherwise the roles of [principal].
 */
@Suppress("DEPRECATION")
internal suspend fun holdsAnyRole(principal: ArcPrincipal, roles: List<String>): Boolean {
    if (roles.isEmpty()) return true
    val evidence = currentCoroutineContext()[RehearsalRoleEvidence] ?: return roles.any(principal::isInRole)
    return roles.any(evidence.heldRoles::contains)
}
