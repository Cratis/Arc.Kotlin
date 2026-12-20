// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.javaspringboot.conformance;

import io.cratis.arc.artifacts.FromServices;
import io.cratis.arc.artifacts.ReadModel;
import io.cratis.arc.authorization.Authorize;
import io.cratis.arc.queries.ObservableState;
import io.cratis.arc.queries.Path;
import java.util.List;
import java.util.concurrent.Flow;

/**
 * The single row of the observable query that requires an authenticated caller.
 *
 * @param id The row identifier.
 * @param revision The published revision.
 */
@ReadModel
@Authorize
public record ConformanceSecuredView(String id, int revision) {
    /**
     * Records execution and returns the secured revision row.
     *
     * @param ledger The execution ledger.
     * @return A publisher of the row.
     */
    @Path("/api/conformance/secured")
    public static Flow.Publisher<List<ConformanceSecuredView>> securedRevisions(@FromServices ConformanceLedger ledger) {
        ledger.secured();
        return new ObservableState<>(List.of(new ConformanceSecuredView("secured", 0)));
    }
}
