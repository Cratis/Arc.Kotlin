// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.javaspringboot.conformance;

import io.cratis.arc.artifacts.FromServices;
import io.cratis.arc.artifacts.ReadModel;
import io.cratis.arc.authorization.AllowAnonymous;
import io.cratis.arc.queries.Path;
import java.util.List;

/** Echoes an integer query argument, so argument conversion is observable. */
@ReadModel
@AllowAnonymous
public record ConformanceEcho(int value) {
    /**
     * Echoes the value as a one-item list, which keeps paging legal.
     *
     * @param value The value to echo.
     * @param ledger The ledger.
     * @return The echoed value.
     */
    @Path("/api/conformance/echo")
    public static List<ConformanceEcho> values(int value, @FromServices ConformanceLedger ledger) {
        ledger.echo();
        return List.of(new ConformanceEcho(value));
    }
}
