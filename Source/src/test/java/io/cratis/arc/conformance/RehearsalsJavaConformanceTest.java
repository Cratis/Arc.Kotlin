// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.conformance;

import io.cratis.arc.auditing.AuditAction;
import io.cratis.arc.auditing.AuditRecord;
import io.cratis.arc.auditing.RehearsalAuditing;
import io.cratis.arc.authorization.ArcPrincipal;
import io.cratis.arc.availability.AvailabilityOverrideEncoding;
import io.cratis.arc.availability.AvailabilityOverrideManifest;
import io.cratis.arc.availability.AvailabilitySwitch;
import io.cratis.arc.rehearsals.RehearsalBuilder;
import io.cratis.arc.rehearsals.RehearsalContext;
import io.cratis.arc.rehearsals.RehearsalDefinition;
import io.cratis.arc.rehearsals.RehearsalHeaders;
import io.cratis.arc.rehearsals.RehearsalRequest;
import io.cratis.arc.rehearsals.RehearsalResolver;
import io.cratis.arc.rehearsals.RehearsalTrust;
import io.cratis.arc.rehearsals.Rehearsals;
import io.cratis.arc.switching.AvailabilityOverridePermission;
import io.cratis.arc.switching.RoleSwitchingPolicy;
import io.cratis.arc.switching.SwitchingOptions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class RehearsalsJavaConformanceTest {
    @Test
    void rehearsalsAreDeclaredAndResolvedFromJava() {
        RehearsalDefinition staging = RehearsalBuilder.rehearsal("Staging")
            .description("Against partners' test systems")
            .grants("Preview")
            .suspends("Payments/Settlement")
            .chronicle(chronicle -> chronicle.allowMerge())
            .build();
        SwitchingOptions options = new SwitchingOptions(false, true, List.of("Tester"), AvailabilityOverridePermission.Narrow, List.of());
        RehearsalResolver resolver = new RehearsalResolver(Rehearsals.of(staging), new RoleSwitchingPolicy(options), options, false, false);

        ArcPrincipal tester = new ArcPrincipal("ada", true, Set.of("Tester"));
        RehearsalContext context = resolver.resolve(
            new RehearsalRequest(tester, Map.of(RehearsalHeaders.REHEARSAL, List.of("staging")))).getContext();

        assertEquals("Staging", context.getName().value());
        assertEquals(RehearsalTrust.Policy, context.getTrust());
        assertEquals(AvailabilityOverridePermission.Narrow, context.getOverridePermission());
        assertTrue(context.getRehearsal().getChronicle().getAllowMerge());
    }

    @Test
    void overridesAreEncodedFromJavaWithThePublishedVector() {
        AvailabilityOverrideManifest manifest = AvailabilityOverrideManifest.from(List.of("Plus", "Preview"), List.of("Fleet", "Fleet/Billing"));
        String encoded = AvailabilityOverrideEncoding.encode(
            manifest, Map.of("audience:Plus", AvailabilitySwitch.On, "part:Fleet/Billing", AvailabilitySwitch.Off));

        assertEquals("v1.69cd5d8b63aa83f5.gQ", encoded);
        assertEquals(List.of("Plus"), AvailabilityOverrideEncoding.decode(encoded, manifest).getOverrides().getEnabledAudiences());
    }

    @Test
    void auditIsALambda() {
        List<AuditRecord> records = new ArrayList<>();
        RehearsalAuditing auditing = new RehearsalAuditing(records::add);
        RehearsalDefinition staging = RehearsalBuilder.rehearsal("Staging").build();

        auditing.admitted(new ArcPrincipal("ada", true), "acme", new RehearsalContext(staging, null, AvailabilityOverridePermission.None, RehearsalTrust.Development));

        assertEquals(AuditAction.NonDefaultContextAccepted, records.get(0).getAction());
        assertEquals(9106, records.get(0).getAction().getEventId());
    }
}
