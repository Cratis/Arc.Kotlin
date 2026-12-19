// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.kotlin.springboot.conformance

import io.cratis.arc.artifacts.Command
import io.cratis.arc.authorization.AllowAnonymous

/** A command with one custom validation rule: the name must not be empty. */
@Command
@AllowAnonymous
public data class RegisterConformanceItem(public val name: String) {
    /** Handles the command by counting it. */
    public fun handle(ledger: ConformanceLedger) {
        ledger.register()
    }
}
