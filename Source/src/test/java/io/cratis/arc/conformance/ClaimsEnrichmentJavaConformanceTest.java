// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.conformance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.cratis.arc.authentication.AsyncAuthenticationHandler;
import io.cratis.arc.authentication.AsyncClaimsTransformation;
import io.cratis.arc.authentication.AsyncRolesProvider;
import io.cratis.arc.authentication.AuthenticationFailureReason;
import io.cratis.arc.authentication.AuthenticationRequestContext;
import io.cratis.arc.authentication.AuthenticationResult;
import io.cratis.arc.authentication.ClaimsTransformationResult;
import io.cratis.arc.authentication.DefaultAuthentication;
import io.cratis.arc.authentication.RolesResult;
import io.cratis.arc.authentication.AsyncAuthenticationHandlerAdapter;
import io.cratis.arc.authentication.AsyncClaimsTransformationAdapter;
import io.cratis.arc.authentication.AsyncRolesProviderAdapter;
import io.cratis.arc.authorization.ArcPrincipal;
import io.cratis.arc.java.JavaAsyncScope;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

/** A Java application supplies claims transformations and roles providers without Kotlin constructs. */
class ClaimsEnrichmentJavaConformanceTest {
    private static final ArcPrincipal CREDENTIAL = new ArcPrincipal("Ada", true, Set.of("Viewer"), "ada", List.of(), null);

    private static AsyncAuthenticationHandler credential() {
        return context -> CompletableFuture.completedFuture(AuthenticationResult.succeeded(CREDENTIAL));
    }

    private static AuthenticationResult authenticate(DefaultAuthentication authentication) {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (JavaAsyncScope scope = JavaAsyncScope.owningExecutorService(executor)) {
            return scope.authentication(authentication)
                    .handleAuthentication(new AuthenticationRequestContext())
                    .toCompletableFuture()
                    .join();
        }
    }

    @Test
    void anAsyncRolesProviderAddsItsRoles() {
        AsyncRolesProvider provider = (principal, context) ->
                CompletableFuture.completedFuture(RolesResult.provided(List.of("Editor", "Viewer")));

        AuthenticationResult result = authenticate(new DefaultAuthentication(
                List.of(new AsyncAuthenticationHandlerAdapter(credential())),
                List.of(),
                List.of(new AsyncRolesProviderAdapter(provider))));

        assertTrue(result.isAuthenticated());
        assertTrue(result.getPrincipal().isInRole("Viewer"));
        assertTrue(result.getPrincipal().isInRole("Editor"));
        assertEquals(2, result.getPrincipal().getRoles().size());
    }

    @Test
    void anAsyncTransformationReplacesThePrincipal() {
        AsyncClaimsTransformation transformation = (principal, context) -> CompletableFuture.completedFuture(
                ClaimsTransformationResult.succeeded(
                        new ArcPrincipal("Ada", true, Set.of("Viewer", "Transformed"), "ada", List.of(), null)));

        AuthenticationResult result = authenticate(new DefaultAuthentication(
                List.of(new AsyncAuthenticationHandlerAdapter(credential())),
                List.of(new AsyncClaimsTransformationAdapter(transformation)),
                List.of()));

        assertTrue(result.getPrincipal().isInRole("Transformed"));
    }

    @Test
    void aFailedRolesResultFailsTheRequest() {
        AsyncRolesProvider provider = (principal, context) -> CompletableFuture.completedFuture(
                RolesResult.failed(AuthenticationFailureReason.of("access unavailable")));

        AuthenticationResult result = authenticate(new DefaultAuthentication(
                List.of(new AsyncAuthenticationHandlerAdapter(credential())),
                List.of(),
                List.of(new AsyncRolesProviderAdapter(provider))));

        assertFalse(result.isAuthenticated());
        assertEquals("access unavailable", result.getFailure().getReason().value());
    }

    @Test
    void theExistingSingleArgumentConstructorStillWorks() {
        AuthenticationResult result = authenticate(new DefaultAuthentication(
                List.of(new AsyncAuthenticationHandlerAdapter(credential()))));

        assertTrue(result.getPrincipal().isInRole("Viewer"));
    }
}
