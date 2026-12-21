// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.javaspringboot.conformance;

import io.cratis.arc.artifacts.Command;
import io.cratis.arc.authorization.AllowAnonymous;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;

/** Records and echoes a temporal slot. */
@Command
@AllowAnonymous
public record ScheduleConformanceSlot(String label, OffsetDateTime at, LocalDate day, Duration length) {
    /**
     * Counts this execution and returns its echo.
     *
     * @param ledger The ledger.
     * @return The echoed values.
     */
    public ConformanceSlotEcho handle(ConformanceLedger ledger) {
        ledger.slot();
        return new ConformanceSlotEcho(label, at, day, length);
    }
}
