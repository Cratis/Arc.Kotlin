// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.kotlin.springboot.conformance

import io.cratis.arc.artifacts.ReadModel
import io.cratis.arc.authorization.AllowAnonymous
import io.cratis.arc.queries.Path
import java.time.LocalDate

/** A query row whose note, count and day can be null. */
@ReadModel
@AllowAnonymous
public data class ConformanceNullableView(
    public val id: String,
    public val note: String?,
    public val count: Int?,
    public val day: LocalDate?
) {
    public companion object {
        /** Returns a populated row followed by a sparse row. */
        @JvmStatic
        @Path("/api/conformance/nullable")
        public fun rows(): List<ConformanceNullableView> = listOf(
            ConformanceNullableView("full", "present", 2, LocalDate.of(2026, 3, 4)),
            ConformanceNullableView("sparse", null, null, null)
        )
    }
}
