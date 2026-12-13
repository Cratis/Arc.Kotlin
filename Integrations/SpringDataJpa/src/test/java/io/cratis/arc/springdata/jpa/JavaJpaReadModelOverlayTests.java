// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springdata.jpa;

import io.cratis.arc.rehearsals.readmodels.ReadModelOverlayLayer;
import io.cratis.arc.springdata.jpa.overlays.ChronicleJpaReadModelTombstones;
import io.cratis.arc.springdata.jpa.overlays.JpaReadModelTombstones;
import io.cratis.arc.springdata.jpa.overlays.OverlayRemovedKey;
import io.cratis.arc.springdata.jpa.overlays.OverlaySql;
import io.cratis.arc.springdata.jpa.overlays.OverlayTable;
import io.cratis.arc.springdata.jpa.overlays.ReadModelOverlayStatementInspector;
import java.util.Arrays;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

final class JavaJpaReadModelOverlayTests {
    @Test
    void overlaysAreConfiguredFromJava() {
        var inspector = new ReadModelOverlayStatementInspector(mock(DataSource.class), (layer, table) -> List.of());
        assertEquals("select * from prices", inspector.inspect("select * from prices"));

        var tombstones = ChronicleJpaReadModelTombstones.postgreSql("jdbc:postgresql://localhost:5432", "chronicle", "Shop", "user", "secret");
        assertEquals("chronicle+es+Shop+Default", tombstones.databaseFor(new ReadModelOverlayLayer(null, "zklycewkdo")));
        assertTrue(JpaReadModelTombstones.NONE.removed(new ReadModelOverlayLayer("staging", null), "prices").isEmpty());

        var sql = OverlaySql.derivedTable(
            new OverlayTable("prices", null, List.of("id", "amount"), List.of("id")),
            Arrays.asList("prices~staging"),
            List.of(List.of(new OverlayRemovedKey("id", "'c'"))),
            null,
            (name, schema) -> "\"" + name + "\"");
        assertTrue(sql.contains("FROM \"prices~staging\""), sql);
        assertTrue(sql.contains("NOT IN ('c')"), sql);
    }
}
