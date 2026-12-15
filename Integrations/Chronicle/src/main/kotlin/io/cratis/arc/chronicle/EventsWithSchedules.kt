// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

@file:JvmName("ChronicleCommandResponses")

package io.cratis.arc.chronicle

import io.cratis.chronicle.eventSequences.EventForEventSourceId
import io.cratis.chronicle.eventSequences.ScheduledEvent

/**
 * Events to append now together with events for Chronicle to append when they are due, committed in one transaction.
 *
 * A command that records a fact and the moment it ends makes two changes that belong together. Return both and Arc commits
 * them together, so a refused event never leaves a schedule behind and a crash never leaves a fact that never ends. The key of
 * a schedule names it, unique in the event sequence; a pending schedule of the same key is replaced. The scheduled event is
 * frozen when the command runs, and event types with personal or protected data are refused.
 */
public class EventsWithSchedules internal constructor(
    events: List<EventForEventSourceId>,
    schedules: List<ScheduledEvent>
) {
    /** Events to append now, in declaration order. At least one is required. */
    public val events: List<EventForEventSourceId> = java.util.List.copyOf(events)

    /** Events to append when they are due. */
    public val schedules: List<ScheduledEvent> = java.util.List.copyOf(schedules)

    public companion object {
        /** Creates the value a command returns, for Kotlin and Java. */
        @JvmStatic
        public fun of(events: List<EventForEventSourceId>, schedules: List<ScheduledEvent>): EventsWithSchedules =
            EventsWithSchedules(events, schedules)
    }
}
