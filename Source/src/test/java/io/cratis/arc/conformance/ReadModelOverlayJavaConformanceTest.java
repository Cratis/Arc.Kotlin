// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.conformance;

import io.cratis.arc.rehearsals.RehearsalContexts;
import io.cratis.arc.rehearsals.RehearsalName;
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlay;
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlayKeys;
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlays;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ReadModelOverlayJavaConformanceTest {
    @Test
    void overlaysAreBuiltAndEnteredFromJava() throws Exception {
        var staging = RehearsalName.of("Staging");
        var branch = ReadModelOverlay.forBranch("simulation-1", staging);

        assertEquals(List.of("staging~hrjj3msa7y", "staging"), branch.getSuffixes());
        assertNull(branch.getForkPoint());
        assertEquals("accounts~staging", ReadModelOverlay.forRehearsal(staging).apply("accounts", 0));
        assertTrue(ReadModelOverlays.current().isProduction());
        assertTrue(RehearsalContexts.onCurrentThread().isProduction());

        var entered = ReadModelOverlays.enter(branch);
        try {
            assertEquals(branch, ReadModelOverlays.current());
        } finally {
            entered.close();
        }
        assertEquals(ReadModelOverlay.PRODUCTION, ReadModelOverlays.current());
        assertTrue(ReadModelOverlayKeys.isCompositeKey(ReadModelOverlayKeys.COMPOSITE_KEY_PREFIX + "a"));
    }
}
