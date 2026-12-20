// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.javaspringboot.conformance;

import io.cratis.arc.artifacts.Command;
import io.cratis.arc.authorization.AllowAnonymous;

/**
 * Publishes successive live revisions for the observable conformance query.
 *
 * @param from The first revision to publish.
 * @param count The number of revisions to publish, clamped to 0 through 64.
 */
@Command
@AllowAnonymous
public record BurstConformanceLive(int from, int count) {
    /**
     * Publishes the burst to the live source before returning.
     *
     * @param source The live source.
     */
    public void handle(ConformanceLiveSource source) {
        int boundedCount = Math.min(Math.max(count, 0), 64);
        for (int offset = 0; offset < boundedCount; offset++) {
            source.set(from + offset);
        }
    }
}
