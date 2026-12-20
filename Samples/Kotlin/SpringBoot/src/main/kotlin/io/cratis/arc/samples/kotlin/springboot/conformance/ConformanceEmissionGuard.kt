// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.kotlin.springboot.conformance

import io.cratis.arc.queries.BlockingObservableQueryEmissionGuard
import io.cratis.arc.queries.ObservableQueryEmissionContext
import io.cratis.arc.queries.ObservableQueryEmissionVerdict
import org.springframework.stereotype.Component

/** Suppresses or denies the marked guarded conformance revisions and allows every other emission. */
@Component
public class ConformanceEmissionGuard : BlockingObservableQueryEmissionGuard {
    /** Checks the revision on the rendered guarded row, if present. */
    override fun guardBlocking(context: ObservableQueryEmissionContext): ObservableQueryEmissionVerdict {
        val row = (context.data as? List<*>)?.firstOrNull() as? ConformanceGuardedView
        return when (row?.revision) {
            SUPPRESS_REVISION -> ObservableQueryEmissionVerdict.SUPPRESS
            DENY_REVISION -> ObservableQueryEmissionVerdict.DENY_AND_TERMINATE
            else -> ObservableQueryEmissionVerdict.ALLOW
        }
    }

    private companion object {
        const val SUPPRESS_REVISION = 1
        const val DENY_REVISION = 3
    }
}
