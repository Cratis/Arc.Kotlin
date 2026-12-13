// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle

import io.cratis.arc.rehearsals.RehearsalContext
import io.cratis.arc.rehearsals.withRehearsal
import io.cratis.chronicle.events.EventContext
import kotlinx.coroutines.CoroutineScope

/**
 * Runs reactor work in the rehearsal of the event it handles, so it resolves the rehearsal's configuration, options and
 * instances (`RehearsalOptions.current()`, `RehearsalInstances.current()`) and Arc commands it executes append to the
 * rehearsal's event store. Events of production run in production.
 *
 * ```kotlin
 * @Reactor
 * class NotifyPartner(private val rehearsals: RehearsalReactors, private val partner: RehearsalInstances<PartnerClient>) {
 *     suspend fun registered(event: AuthorRegistered, context: EventContext) = rehearsals.runIn(context) {
 *         partner.current().notify(event)
 *     }
 * }
 * ```
 */
public class RehearsalReactors(private val rehearsals: ChronicleRehearsals) {
    /** The rehearsal context of work handling an event with [context]. */
    public fun contextOf(context: EventContext): RehearsalContext = rehearsals.contextOf(context)

    /** Runs [block] in the rehearsal of the event with [context]. */
    public suspend fun <T> runIn(context: EventContext, block: suspend CoroutineScope.() -> T): T =
        withRehearsal(rehearsals.contextOf(context), block)
}
