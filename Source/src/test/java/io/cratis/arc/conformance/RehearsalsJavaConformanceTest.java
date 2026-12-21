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
import io.cratis.arc.availability.AvailabilityExpression;
import io.cratis.arc.java.AsyncSwitchingPolicy;
import io.cratis.arc.java.AsyncSwitchingPolicyAdapter;
import io.cratis.arc.rehearsals.RehearsalAccess;
import io.cratis.arc.rehearsals.RehearsalBuilder;
import io.cratis.arc.rehearsals.RehearsalContext;
import io.cratis.arc.rehearsals.RehearsalDefinition;
import io.cratis.arc.rehearsals.RehearsalHeaders;
import io.cratis.arc.rehearsals.RehearsalRequest;
import io.cratis.arc.rehearsals.RehearsalResolver;
import io.cratis.arc.rehearsals.RehearsalRoleEvidence;
import io.cratis.arc.rehearsals.RehearsalTrust;
import io.cratis.arc.rehearsals.Rehearsals;
import io.cratis.arc.switching.AvailabilityOverridePermission;
import io.cratis.arc.switching.SwitchingOptions;
import io.cratis.arc.switching.SwitchingPolicy;
import java.net.URI;
import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import kotlin.coroutines.CoroutineContext;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class RehearsalsJavaConformanceTest {
    @Test
    void rehearsalsAreDeclaredAndResolvedFromJava() {
        RehearsalDefinition staging = RehearsalBuilder.rehearsal("Staging")
            .description("Against partners' test systems")
            .grants("Preview")
            .suspends("Payments/Settlement")
            .chronicle(chronicle -> chronicle.allowMerge())
            .availableFor("Rehearsers")
            .available(AvailabilityExpression.availableNot("Suspended"))
            .authorize("RehearsalUsers")
            .allowsOverrides(AvailabilityOverridePermission.Narrow, overrides -> overrides.availableFor("Testers").authorize("RehearsalUsers"))
            .build();
        SwitchingOptions options = new SwitchingOptions(false, true);
        SwitchingPolicy policy = new AsyncSwitchingPolicyAdapter(new AsyncSwitchingPolicy() {
            @Override
            public CompletionStage<RehearsalAccess> accessTo(ArcPrincipal principal, String tenantId, RehearsalDefinition rehearsal) {
                return CompletableFuture.completedFuture(RehearsalAccess.Selectable);
            }

            @Override
            public CompletionStage<AvailabilityOverridePermission> overridePermissionFor(ArcPrincipal principal, String tenantId, RehearsalDefinition rehearsal) {
                return CompletableFuture.completedFuture(AvailabilityOverridePermission.None);
            }
        });
        RehearsalResolver resolver = new RehearsalResolver(Rehearsals.of(staging), policy, options, true);

        ArcPrincipal tester = new ArcPrincipal("ada", true, Set.of("Tester"));
        RehearsalContext context = resolver.resolveWithoutPolicy(
            new RehearsalRequest(tester, Map.of(RehearsalHeaders.REHEARSAL, List.of("staging")))).getContext();

        assertEquals("Staging", context.getName().value());
        assertEquals(RehearsalTrust.Development, context.getTrust());
        assertEquals(AvailabilityOverridePermission.Widen, context.getOverridePermission());
        assertTrue(context.getRehearsal().getChronicle().getAllowMerge());
        assertEquals(2, staging.getAccess().getAvailability().size());
        assertEquals("RehearsalUsers", staging.getAccess().getPolicy());
        assertEquals(AvailabilityOverridePermission.Narrow, staging.getOverrides().getPermission());
        assertEquals("RehearsalUsers", staging.getOverrides().getGates().getPolicy());
        assertEquals("not-available", RehearsalAccess.NotAvailable.getWireName());
    }

    @Test
    @SuppressWarnings("deprecation")
    void principalBoundEvidenceCanReplaceLegacyEvidenceInAJavaCoroutineContext() {
        CoroutineContext legacy = new RehearsalRoleEvidence(List.of("Tester"));
        var bound = new RehearsalRoleEvidence(new ArcPrincipal("ada", true), List.of("Tester"));

        assertSame(bound, legacy.plus(bound).get(RehearsalRoleEvidence.Key));
    }

    @Test
    void aJavaClientCanSendItsRehearsalExpectation() {
        var request = HttpRequest.newBuilder(URI.create("https://example.test/api/orders"))
            .header(RehearsalHeaders.EXPECTED_REHEARSAL, "Staging")
            .build();

        assertEquals(List.of("Staging"), request.headers().allValues("x-cratis-expected-rehearsal"));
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
