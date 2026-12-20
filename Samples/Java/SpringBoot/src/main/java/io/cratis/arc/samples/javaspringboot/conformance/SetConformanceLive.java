// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.javaspringboot.conformance;

import io.cratis.arc.artifacts.Command;
import io.cratis.arc.authorization.AllowAnonymous;

/**
 * Sets the live revision that the observable conformance query publishes.
 *
 * @param revision The revision to publish.
 */
@Command
@AllowAnonymous
public record SetConformanceLive(int revision) {
    /**
     * Handles the command by publishing the revision.
     *
     * @param source The live source.
     */
    public void handle(ConformanceLiveSource source) {
        source.set(revision);
    }
}
