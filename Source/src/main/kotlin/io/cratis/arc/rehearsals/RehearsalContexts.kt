// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

@file:JvmName("RehearsalContexts")

package io.cratis.arc.rehearsals

import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withContext

/**
 * The rehearsal context of the current coroutine, or [RehearsalContext.PRODUCTION] when none was established.
 *
 * A coroutine that does not carry a rehearsal itself, such as one `runBlocking` starts inside work of a rehearsal, sees
 * the rehearsal of the work running on its thread.
 */
public suspend fun currentRehearsalContext(): RehearsalContext =
    coroutineContext[RehearsalCoroutineContext]?.rehearsal ?: rehearsalContextOnCurrentThread()

/** The rehearsal the current coroutine runs in, or `null` for production. */
public suspend fun currentRehearsal(): RehearsalName? = currentRehearsalContext().name

/** Runs [block] in [context], for work the application starts in a rehearsal itself, such as handling an event of it. */
public suspend fun <T> withRehearsal(context: RehearsalContext, block: suspend CoroutineScope.() -> T): T =
    withContext(RehearsalCoroutineContext(context), block)

/**
 * The rehearsal context of the work running on the current thread, for blocking code such as a Spring Data repository
 * or a Java service a query calls; [RehearsalContext.PRODUCTION] outside such work.
 *
 * Work carrying a [RehearsalCoroutineContext] makes its rehearsal visible on every thread it runs on, for as long as it
 * runs there.
 */
@JvmName("onCurrentThread")
public fun rehearsalContextOnCurrentThread(): RehearsalContext =
    RehearsalCoroutineContext.onThread.get() ?: RehearsalContext.PRODUCTION

/**
 * Runs the blocking work that follows on the current thread in [context] until the returned scope is closed, for Java
 * work the application starts in a rehearsal itself. Coroutines use [withRehearsal], which follows the work across
 * threads.
 */
@JvmName("enter")
public fun enterRehearsalOnCurrentThread(context: RehearsalContext): AutoCloseable {
    val previous = RehearsalCoroutineContext.onThread.get()
    RehearsalCoroutineContext.onThread.set(context)
    return AutoCloseable {
        if (previous == null) RehearsalCoroutineContext.onThread.remove() else RehearsalCoroutineContext.onThread.set(previous)
    }
}
