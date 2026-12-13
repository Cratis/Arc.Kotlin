// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals.readmodels

import io.cratis.arc.rehearsals.rehearsalContextOnCurrentThread
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ThreadContextElement

/**
 * The [ReadModelOverlay] the read models of the current work are read through.
 *
 * Read model stores, such as the Spring Data MongoDB and JPA integrations, read [current] when a query runs: the overlay
 * entered for the work, otherwise that of the rehearsal the work runs in, otherwise production. Enter another overlay to
 * read, for instance, the read models of a branch:
 *
 * ```kotlin
 * val prices = withReadModelOverlay(branch.readModelOverlay()) { repository.findAll() }
 * ```
 *
 * ```java
 * try (var entered = ReadModelOverlays.enter(overlay)) {
 *     return repository.findAll();
 * }
 * ```
 */
public object ReadModelOverlays {
    private val entered: ThreadLocal<ReadModelOverlay?> = ThreadLocal()

    /**
     * The overlay of the work running on the current thread: the one entered, otherwise that of the rehearsal the work
     * runs in, otherwise [ReadModelOverlay.PRODUCTION].
     */
    @JvmStatic
    public fun current(): ReadModelOverlay =
        entered.get() ?: rehearsalContextOnCurrentThread().name?.let(ReadModelOverlay::forRehearsal) ?: ReadModelOverlay.PRODUCTION

    /**
     * Reads read models through [overlay] on the current thread until the returned scope is closed, for blocking code.
     * Coroutines use [withReadModelOverlay], which follows the work across threads.
     */
    @JvmStatic
    public fun enter(overlay: ReadModelOverlay): AutoCloseable {
        val previous = entered.get()
        entered.set(overlay)
        return AutoCloseable { restore(previous) }
    }

    /** A coroutine context element that reads read models through [overlay] wherever the coroutine runs. */
    @JvmStatic
    public fun asContextElement(overlay: ReadModelOverlay): CoroutineContext.Element = Element(overlay)

    private fun restore(previous: ReadModelOverlay?) {
        if (previous == null) entered.remove() else entered.set(previous)
    }

    private class Element(private val overlay: ReadModelOverlay) :
        AbstractCoroutineContextElement(Element),
        ThreadContextElement<ReadModelOverlay?> {
        companion object Key : CoroutineContext.Key<Element>

        override fun updateThreadContext(context: CoroutineContext): ReadModelOverlay? {
            val previous = entered.get()
            entered.set(overlay)
            return previous
        }

        override fun restoreThreadContext(context: CoroutineContext, oldState: ReadModelOverlay?) = restore(oldState)
    }
}
