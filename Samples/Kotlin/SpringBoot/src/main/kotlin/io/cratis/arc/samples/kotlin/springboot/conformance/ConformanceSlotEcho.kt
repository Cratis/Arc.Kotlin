// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.kotlin.springboot.conformance

import java.time.Duration
import java.time.LocalDate
import java.time.OffsetDateTime

/** The handler response from [ScheduleConformanceSlot]. */
public data class ConformanceSlotEcho(
    public val label: String,
    public val at: OffsetDateTime,
    public val day: LocalDate,
    public val length: Duration?
)
