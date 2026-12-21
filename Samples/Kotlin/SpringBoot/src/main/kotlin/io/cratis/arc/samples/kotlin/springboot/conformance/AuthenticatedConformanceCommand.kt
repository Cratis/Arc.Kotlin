// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.kotlin.springboot.conformance

import io.cratis.arc.artifacts.Command
import io.cratis.arc.authorization.Authorize

/** A command that requires an authenticated caller and no particular role. */
@Command
@Authorize
public data class AuthenticatedConformanceCommand(public val note: String) {
    /** Handles the command by counting it. */
    public fun handle(ledger: ConformanceLedger) {
        ledger.authenticated()
    }
}
