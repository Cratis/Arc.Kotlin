// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.kotlin.springboot.conformance

import io.cratis.arc.artifacts.Command
import io.cratis.arc.authorization.AllowAnonymous
import java.time.Duration
import java.time.LocalDate
import java.time.OffsetDateTime

/** Records and echoes a temporal slot. */
@Command
@AllowAnonymous
public data class ScheduleConformanceSlot(
    public val label: String,
    public val at: OffsetDateTime,
    public val day: LocalDate,
    public val length: Duration? = null
) {
    /** Counts this execution and returns its echo. */
    public fun handle(ledger: ConformanceLedger): ConformanceSlotEcho {
        ledger.slot()
        return ConformanceSlotEcho(label, at, day, length)
    }
}
