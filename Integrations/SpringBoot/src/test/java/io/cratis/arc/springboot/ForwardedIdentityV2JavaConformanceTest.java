// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot;

import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ForwardedIdentityV2JavaConformanceTest {
    @Test
    void javaImplementsThePersonDirectoryTheNonceStoreAndTheBearerVerifierAsLambdas() {
        ForwardedCallerPersonDirectory persons = (issuer, subject) -> "https://identity.example.test".equals(issuer) ? "person-" + subject : null;
        assertEquals("person-s", persons.find("https://identity.example.test", "s"));
        assertNull(persons.find("https://other.example.test", "s"));

        ForwardedIdentityNonceStore store = (aud, kid, nonce, timestamp, now) -> ForwardedIdentityNonceReservation.UNAVAILABLE;
        assertEquals(ForwardedIdentityNonceReservation.UNAVAILABLE, store.reserve("example-api", "k1", "n", 1L, 1L));

        ForwardedBearerVerifier bearers = (kind, authorization) -> kind == ForwardedBearerKind.OAUTH
            ? new VerifiedForwardedBearer(kind, "https://identity.example.test", "s", "person-1", "credential-1", Set.of("read"), "tenant-1")
            : null;
        VerifiedForwardedBearer verified = bearers.verify(ForwardedBearerKind.OAUTH, "Bearer token");
        assertEquals(Set.of("read"), verified.getScopes());
        assertEquals("tenant-1", verified.getTenant());
        assertNull(bearers.verify(ForwardedBearerKind.PERSONAL_ACCESS_TOKEN, "Bearer example_pat_x"));
        assertThrows(IllegalArgumentException.class,
            () -> new VerifiedForwardedBearer(ForwardedBearerKind.OAUTH, "", "s", "p", "c"));
    }

    @Test
    void theProcessLocalNonceStoreAcceptsANonceOnceWithinItsLifetimeAndRefusesWhenFull() {
        ProcessLocalForwardedIdentityNonceStore store = new ProcessLocalForwardedIdentityNonceStore(2);
        assertEquals(ForwardedIdentityNonceReservation.RESERVED, store.reserve("example-api", "k1", "a", 100L, 100L));
        assertEquals(ForwardedIdentityNonceReservation.REPLAYED, store.reserve("example-api", "k1", "a", 100L, 160L));
        assertEquals(ForwardedIdentityNonceReservation.RESERVED, store.reserve("example-api", "k2", "a", 100L, 100L));
        assertEquals(ForwardedIdentityNonceReservation.UNAVAILABLE, store.reserve("example-api", "k1", "b", 100L, 100L));
        assertEquals(ForwardedIdentityNonceReservation.RESERVED, store.reserve("example-api", "k1", "a", 100L, 161L));
    }

    @Test
    void anEndpointRefusingForwardedIdentityRecognizesEveryV2Header() {
        assertTrue(ForwardedIdentityV2Headers.includes("X-Cratis-Forwarded-Identity-Signature"));
        assertTrue(ForwardedIdentityV2Headers.includes("x-ms-client-principal-name"));
        assertTrue(ForwardedIdentityV2Headers.includes("x-cratis-on-behalf-actor"));
        assertTrue(ForwardedIdentityV2Headers.includes("X-Cratis-Token-Scope"));
        assertTrue(ForwardedIdentityV2Headers.includes("x-example-tenant", "X-Example-Tenant"));
        assertFalse(ForwardedIdentityV2Headers.includes("x-example-tenant"));
        assertFalse(ForwardedIdentityV2Headers.includes("authorization"));
        assertFalse(ForwardedIdentityV2Headers.includes("x-cratis-rehearsal"));
        assertTrue(ForwardedIdentityV2Headers.COVERED_HEADERS.contains("x-cratis-forwarded-token-sha256"));
    }
}
