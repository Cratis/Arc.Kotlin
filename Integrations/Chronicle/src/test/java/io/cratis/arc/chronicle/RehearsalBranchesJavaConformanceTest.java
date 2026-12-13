// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle;

import io.cratis.arc.rehearsals.RehearsalBuilder;
import io.cratis.arc.rehearsals.RehearsalContexts;
import io.cratis.arc.rehearsals.Rehearsals;
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlays;
import io.cratis.chronicle.branches.BranchId;
import io.cratis.chronicle.branches.BranchName;
import io.cratis.chronicle.branches.IBranch;
import java.lang.reflect.Proxy;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class RehearsalBranchesJavaConformanceTest {
    @Test
    void javaWorkRunsInABranchAndReadsThroughItsOverlay() throws Exception {
        ChronicleRehearsals rehearsals = new ChronicleRehearsals(Rehearsals.of(RehearsalBuilder.rehearsal("Staging").build()));
        RehearsalBranches branches = new RehearsalBranches(tenant -> null, rehearsals);
        IBranch ofStaging = branch("Staging");

        List<String> suffixes = branches.callIn(ofStaging, () -> {
            assertSame(ofStaging, BranchContexts.onCurrentThread());
            assertEquals("Staging", RehearsalContexts.onCurrentThread().getName().value());
            return ReadModelOverlays.current().getSuffixes();
        });

        assertEquals(List.of("staging~hrjj3msa7y", "staging"), suffixes);
        assertEquals(List.of("staging~hrjj3msa7y", "staging"), BranchReadModelOverlays.of(ofStaging).getSuffixes());
        assertNull(BranchContexts.onCurrentThread());
        assertTrue(ReadModelOverlays.current().isProduction());
    }

    private static IBranch branch(String origin) {
        return (IBranch) Proxy.newProxyInstance(IBranch.class.getClassLoader(), new Class<?>[] {IBranch.class}, (proxy, method, args) ->
            switch (method.getName()) {
                case "getName" -> new BranchName("Simulation");
                case "getId" -> new BranchId("simulation-1");
                case "getOrigin" -> origin;
                case "getNamespace" -> "tenant~staging~hrjj3msa7y";
                default -> throw new UnsupportedOperationException(method.getName());
            });
    }
}
