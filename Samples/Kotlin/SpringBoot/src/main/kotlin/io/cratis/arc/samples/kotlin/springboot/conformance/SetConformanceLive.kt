// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.kotlin.springboot.conformance

import io.cratis.arc.artifacts.Command
import io.cratis.arc.authorization.AllowAnonymous

/** Sets the live revision that the observable conformance query publishes. */
@Command
@AllowAnonymous
public data class SetConformanceLive(public val revision: Int) {
    /** Handles the command by publishing the revision. */
    public fun handle(source: ConformanceLiveSource) {
        source.set(revision)
    }
}
