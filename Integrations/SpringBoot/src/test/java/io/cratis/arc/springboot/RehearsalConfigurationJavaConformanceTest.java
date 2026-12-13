// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot;

import io.cratis.arc.rehearsals.ForwardedRehearsalProof;
import io.cratis.arc.rehearsals.RehearsalBuilder;
import io.cratis.arc.rehearsals.RehearsalName;
import io.cratis.arc.rehearsals.Rehearsals;
import io.cratis.arc.springboot.rehearsals.RehearsalConfiguration;
import io.cratis.arc.springboot.rehearsals.RehearsalInstances;
import io.cratis.arc.springboot.rehearsals.RehearsalOptions;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class RehearsalConfigurationJavaConformanceTest {
    /** Options bound from {@code partner-api}. */
    public static final class PartnerApi {
        private String baseUrl = "";

        /** Gets the base URL. */
        public String getBaseUrl() {
            return baseUrl;
        }

        /** Sets the base URL. */
        public void setBaseUrl(String value) {
            baseUrl = value;
        }
    }

    @Test
    void rehearsalOptionsAndInstancesAreUsableFromJava() {
        MockEnvironment environment = new MockEnvironment()
            .withProperty("partner-api.base-url", "https://api.partner.com")
            .withProperty("rehearsals.Staging.partner-api.base-url", "https://sandbox.partner.com");
        RehearsalConfiguration configuration = new RehearsalConfiguration(
            environment, Rehearsals.of(RehearsalBuilder.rehearsal("Staging").build()));
        RehearsalName staging = RehearsalName.of("Staging");

        RehearsalOptions<PartnerApi> options = configuration.options("partner-api", PartnerApi.class);
        assertEquals("https://sandbox.partner.com", options.forRehearsal(staging).getBaseUrl());
        assertEquals("https://api.partner.com", options.getProduction().getBaseUrl());

        try (RehearsalInstances<String> urls = configuration.instances("PartnerUrl", "partner-api", section -> section.value("base-url"))) {
            assertEquals("https://sandbox.partner.com", urls.forRehearsal(staging));
        }
    }

    @Test
    void switchingPropertiesAndProofVerifierAreJavaFriendly() {
        ArcSwitchingProperties switching = new ArcSwitchingProperties();
        switching.setAllowRehearsalSwitching(true);
        assertTrue(switching.toOptions().isSelectionOffered());

        ArcForwardedIdentityProperties forwarded = new ArcForwardedIdentityProperties();
        ArcForwardedIdentityProperties.Key key = new ArcForwardedIdentityProperties.Key();
        key.setKeyId("k1");
        key.setSecretBase64("AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=");
        forwarded.setEnabled(true);
        forwarded.setAudience("arc-test");
        forwarded.setKeys(java.util.List.of(key));
        assertEquals("k1", forwarded.getKeys().get(0).getKeyId());
        assertTrue(!key.toString().contains("AAECAw"));

        ArcRehearsalProofVerifier verifier = request -> request.getHeader("x-proof") == null
            ? null
            : new ForwardedRehearsalProof(request.getHeader("x-proof"), null, "none");
        assertNull(verifier.verify(new MockHttpServletRequest()));
    }
}
