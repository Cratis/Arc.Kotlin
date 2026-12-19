// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.javaspringboot.conformance;

import io.cratis.arc.artifacts.Command;
import io.cratis.arc.authorization.Authorize;

/** A command that requires an authenticated caller and no particular role. */
@Command
@Authorize
public record AuthenticatedConformanceCommand(String note) {
    /**
     * Handles the command by counting it.
     *
     * @param ledger The ledger.
     */
    public void handle(ConformanceLedger ledger) {
        ledger.authenticated();
    }
}
