// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.javaspringboot.conformance;

import io.cratis.arc.artifacts.FromServices;
import io.cratis.arc.artifacts.ReadModel;
import io.cratis.arc.authorization.AllowAnonymous;
import io.cratis.arc.queries.Path;
import java.util.List;

/** A row from the fixed data set used to check paging and sorting. */
@ReadModel
@AllowAnonymous
public record ConformanceRankedView(String id, String title, int rank) {
    /**
     * Returns rows in declaration order so the query pipeline can sort and page them.
     *
     * @param ledger The ledger.
     * @return The ranked rows.
     */
    @Path("/api/conformance/ranked")
    public static List<ConformanceRankedView> rankedRows(@FromServices ConformanceLedger ledger) {
        ledger.ranked();
        return List.of(
            new ConformanceRankedView("d", "Dogwood", 20),
            new ConformanceRankedView("a", "Aspen", 30),
            new ConformanceRankedView("e", "Elm", 40),
            new ConformanceRankedView("b", "Birch", 10),
            new ConformanceRankedView("c", "Cedar", 50));
    }
}
