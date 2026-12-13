// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ThreadContextElement

/**
 * Coroutine context element carrying the [RehearsalContext] of one unit of work.
 *
 * Hosts install it when they start the coroutine of an admitted request; it follows the work across dispatchers and into
 * child coroutines, the same way [io.cratis.arc.tenancy.TenantCoroutineContext] carries the tenant.
 *
 * While the work runs on a thread, the rehearsal is also visible to the blocking code it calls, such as a Spring Data
 * repository whose reads go through a read model overlay; see [RehearsalContexts.onCurrentThread].
 */
public class RehearsalCoroutineContext(
    /** The rehearsal context of the work. */
    public val rehearsal: RehearsalContext
) : AbstractCoroutineContextElement(Key), ThreadContextElement<RehearsalContext?> {
    /** Key for locating [RehearsalCoroutineContext] in a [CoroutineContext]. */
    public companion object Key : CoroutineContext.Key<RehearsalCoroutineContext> {
        internal val onThread: ThreadLocal<RehearsalContext?> = ThreadLocal()
    }

    override fun updateThreadContext(context: CoroutineContext): RehearsalContext? {
        val previous = onThread.get()
        onThread.set(rehearsal)
        return previous
    }

    override fun restoreThreadContext(context: CoroutineContext, oldState: RehearsalContext?) {
        if (oldState == null) onThread.remove() else onThread.set(oldState)
    }
}
