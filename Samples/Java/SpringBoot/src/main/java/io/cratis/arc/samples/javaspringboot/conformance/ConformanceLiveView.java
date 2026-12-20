// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.javaspringboot.conformance;

import io.cratis.arc.artifacts.FromServices;
import io.cratis.arc.artifacts.ReadModel;
import io.cratis.arc.authorization.AllowAnonymous;
import io.cratis.arc.queries.Path;
import java.util.List;
import java.util.concurrent.Flow;

/**
 * The single row of the observable conformance query.
 *
 * @param id The row identifier.
 * @param revision The published revision.
 */
@ReadModel
@AllowAnonymous
public record ConformanceLiveView(String id, int revision) {
    /**
     * Observes the live revision row.
     *
     * @param source The live source.
     * @return A publisher of the row.
     */
    @Path("/api/conformance/live")
    public static Flow.Publisher<List<ConformanceLiveView>> liveRevisions(@FromServices ConformanceLiveSource source) {
        return source.observe();
    }
}
