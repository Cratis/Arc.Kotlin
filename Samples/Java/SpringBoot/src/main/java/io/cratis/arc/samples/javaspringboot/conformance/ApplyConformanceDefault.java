// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.javaspringboot.conformance;

import io.cratis.arc.artifacts.Command;
import io.cratis.arc.authorization.AllowAnonymous;

/** Records and echoes a channel. */
@Command
@AllowAnonymous
public record ApplyConformanceDefault(String label, String channel) {
    /**
     * Counts this execution and returns its echo.
     *
     * @param ledger The ledger.
     * @return The echoed values.
     */
    public ConformanceDefaultEcho handle(ConformanceLedger ledger) {
        ledger.defaulted();
        return new ConformanceDefaultEcho(label, channel);
    }
}
