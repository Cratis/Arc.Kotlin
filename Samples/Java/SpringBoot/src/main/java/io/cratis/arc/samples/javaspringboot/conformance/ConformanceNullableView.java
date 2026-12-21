// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.javaspringboot.conformance;

import io.cratis.arc.artifacts.ReadModel;
import io.cratis.arc.authorization.AllowAnonymous;
import io.cratis.arc.queries.Path;
import java.time.LocalDate;
import java.util.List;

/** A query row whose note, count and day can be null. */
@ReadModel
@AllowAnonymous
public record ConformanceNullableView(String id, String note, Integer count, LocalDate day) {
    /**
     * Returns a populated row followed by a sparse row.
     *
     * @return The two rows.
     */
    @Path("/api/conformance/nullable")
    public static List<ConformanceNullableView> rows() {
        return List.of(
            new ConformanceNullableView("full", "present", 2, LocalDate.of(2026, 3, 4)),
            new ConformanceNullableView("sparse", null, null, null));
    }
}
