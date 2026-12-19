// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.kotlin.springboot.conformance

import io.cratis.arc.artifacts.Command
import io.cratis.arc.authorization.AllowAnonymous

/** Records and echoes a nullable note. */
@Command
@AllowAnonymous
public data class RecordConformanceNote(
    public val label: String,
    public val note: String?
) {
    /** Counts this execution and returns its echo. */
    public fun handle(ledger: ConformanceLedger): ConformanceNoteEcho {
        ledger.note()
        return ConformanceNoteEcho(label, note)
    }
}
