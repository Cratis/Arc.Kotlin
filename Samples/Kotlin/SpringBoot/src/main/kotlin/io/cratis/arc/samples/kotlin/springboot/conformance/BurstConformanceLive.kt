// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.kotlin.springboot.conformance

import io.cratis.arc.artifacts.Command
import io.cratis.arc.authorization.AllowAnonymous

/**
 * Publishes successive live revisions for the observable conformance query.
 *
 * @property from The first revision to publish.
 * @property count The number of revisions to publish, clamped to 0 through 64.
 */
@Command
@AllowAnonymous
public data class BurstConformanceLive(public val from: Int, public val count: Int) {
    /** Publishes the burst to the live [source] before returning. */
    public fun handle(source: ConformanceLiveSource) {
        repeat(count.coerceIn(0, 64)) { offset -> source.set(from + offset) }
    }
}
