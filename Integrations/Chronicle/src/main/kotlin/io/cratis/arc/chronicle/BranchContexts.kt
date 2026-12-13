// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

@file:JvmName("BranchContexts")

package io.cratis.arc.chronicle

import io.cratis.chronicle.branches.IBranch
import kotlin.coroutines.coroutineContext

/**
 * The branch the current work runs in, or `null` outside a branch.
 *
 * A coroutine that does not carry a branch itself, such as one `runBlocking` starts inside work in a branch, sees the
 * branch of the work running on its thread.
 */
public suspend fun currentBranch(): IBranch? = coroutineContext[BranchCoroutineContext]?.branch ?: branchOnCurrentThread()

/** The branch the work running on the current thread runs in, for blocking code; `null` outside a branch. */
@JvmName("onCurrentThread")
public fun branchOnCurrentThread(): IBranch? = BranchCoroutineContext.onThread.get()

internal fun enterBranchOnCurrentThread(branch: IBranch): AutoCloseable {
    val previous = BranchCoroutineContext.onThread.get()
    BranchCoroutineContext.onThread.set(branch)
    return AutoCloseable { if (previous == null) BranchCoroutineContext.onThread.remove() else BranchCoroutineContext.onThread.set(previous) }
}
