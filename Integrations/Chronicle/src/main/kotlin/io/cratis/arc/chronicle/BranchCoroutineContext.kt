// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle

import io.cratis.chronicle.branches.IBranch
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ThreadContextElement

/**
 * Coroutine context element carrying the branch work runs in, entered with [RehearsalBranches.runIn].
 *
 * Arc commands executed in the work append to the branch's event store, and a branch cannot be started from it. The
 * branch is never selected by a caller: Arc ignores the `x-cratis-branch` header. While the work runs on a thread, the
 * branch is also visible to the blocking code it calls.
 */
public class BranchCoroutineContext(
    /** The branch the work runs in. */
    public val branch: IBranch
) : AbstractCoroutineContextElement(Key), ThreadContextElement<IBranch?> {
    /** Key for locating [BranchCoroutineContext] in a [CoroutineContext]. */
    public companion object Key : CoroutineContext.Key<BranchCoroutineContext> {
        internal val onThread: ThreadLocal<IBranch?> = ThreadLocal()
    }

    override fun updateThreadContext(context: CoroutineContext): IBranch? {
        val previous = onThread.get()
        onThread.set(branch)
        return previous
    }

    override fun restoreThreadContext(context: CoroutineContext, oldState: IBranch?) {
        if (oldState == null) onThread.remove() else onThread.set(oldState)
    }
}
