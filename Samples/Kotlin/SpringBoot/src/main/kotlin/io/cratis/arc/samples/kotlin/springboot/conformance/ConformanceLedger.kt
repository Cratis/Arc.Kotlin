// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.kotlin.springboot.conformance

import org.springframework.stereotype.Component
import java.util.concurrent.atomic.AtomicInteger

/** Counts handler executions so the paired HTTP conformance fixture can prove a rejected request never ran. */
@Component
public class ConformanceLedger {
    private val register = AtomicInteger()
    private val authenticated = AtomicInteger()
    private val admin = AtomicInteger()
    private val echo = AtomicInteger()

    /** Records one executed [RegisterConformanceItem]. */
    public fun register() {
        register.incrementAndGet()
    }

    /** Records one executed [AuthenticatedConformanceCommand]. */
    public fun authenticated() {
        authenticated.incrementAndGet()
    }

    /** Records one executed [AdminConformanceCommand]. */
    public fun admin() {
        admin.incrementAndGet()
    }

    /** Records one executed [ConformanceEcho] query. */
    public fun echo() {
        echo.incrementAndGet()
    }

    /** Reads the current counters. */
    public fun snapshot(): ConformanceLedgerView =
        ConformanceLedgerView(register.get(), authenticated.get(), admin.get(), echo.get())
}
