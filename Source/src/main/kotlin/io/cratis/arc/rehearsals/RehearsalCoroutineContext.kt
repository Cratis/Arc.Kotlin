// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Coroutine context element carrying the [RehearsalContext] of one unit of work.
 *
 * Hosts install it when they start the coroutine of an admitted request; it follows the work across dispatchers and into
 * child coroutines, the same way [io.cratis.arc.tenancy.TenantCoroutineContext] carries the tenant.
 */
public class RehearsalCoroutineContext(
    /** The rehearsal context of the work. */
    public val rehearsal: RehearsalContext
) : AbstractCoroutineContextElement(Key) {
    /** Key for locating [RehearsalCoroutineContext] in a [CoroutineContext]. */
    public companion object Key : CoroutineContext.Key<RehearsalCoroutineContext>
}
