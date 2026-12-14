// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot;

import io.cratis.arc.artifacts.ArcArtifactModule;
import io.cratis.arc.authorization.ArcPrincipal;
import io.cratis.arc.identity.AsyncIdentityDetailsProvider;
import io.cratis.arc.identity.IdentityDetails;
import io.cratis.arc.identity.IdentityProviderContext;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = ForwardedIdentitySecurityChainJavaConformanceTest.Application.class, properties = {
    "cratis.arc.forwarded-identity.enabled=true",
    "cratis.arc.forwarded-identity.audience=arc-test",
    "cratis.arc.forwarded-identity.keys[0].key-id=k1",
    "cratis.arc.forwarded-identity.keys[0].secret-base64=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="
})
@AutoConfigureMockMvc
final class ForwardedIdentitySecurityChainJavaConformanceTest {
    static final AtomicReference<Object> SEEN = new AtomicReference<>();

    @Autowired private MockMvc mvc;

    private MockHttpServletRequestBuilder signed(String path) {
        Map<String, String> headers = ForwardedIdentitySigner.INSTANCE.getBASE_HEADERS();
        MockHttpServletRequestBuilder request = get(path);
        headers.forEach(request::header);
        return request.header("x-cratis-forwarded-identity-signature", ForwardedIdentitySigner.INSTANCE.envelope(
            "v1", "GET", path, headers, Instant.now().getEpochSecond(), ForwardedIdentitySigner.INSTANCE.nonce(),
            ForwardedIdentitySigner.AUDIENCE));
    }

    @Test
    void aVerifiedForwardedIdentityIsTheSpringSecurityAuthenticationOfAJavaChain() throws Exception {
        mvc.perform(get("/secured")).andExpect(status().isUnauthorized());
        mvc.perform(signed("/secured")).andExpect(status().isOk()).andExpect(content().string("u"));
        assertTrue(SEEN.get() instanceof ArcForwardedIdentityAuthentication);
        ArcPrincipal principal = ((ArcForwardedIdentityAuthentication) SEEN.get()).getArcPrincipal();
        assertEquals("n", principal.getName());
    }

    @Test
    void aForwardedIdentityThatDoesNotVerifyLeavesTheChainUnauthenticated() throws Exception {
        MockHttpServletRequestBuilder request = signed("/secured").header("x-ms-client-principal-name", "someone-else");
        mvc.perform(request).andExpect(status().isUnauthorized());
    }

    @RestController
    static class SecuredController {
        @GetMapping("/secured")
        String secured() {
            SEEN.set(SecurityContextHolder.getContext().getAuthentication());
            return ((ArcPrincipal) SecurityContextHolder.getContext().getAuthentication().getPrincipal()).getId();
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = UserDetailsServiceAutoConfiguration.class)
    static class Application {
        @Bean
        SecurityFilterChain applicationChain(HttpSecurity http, ArcForwardedIdentityAuthenticationFilter forwardedIdentity) throws Exception {
            http.addFilterBefore(forwardedIdentity, AnonymousAuthenticationFilter.class);
            http.authorizeHttpRequests(rules -> rules.anyRequest().authenticated());
            http.exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, failure) -> response.setStatus(401)));
            return http.build();
        }

        @Bean
        SecuredController securedController() {
            return new SecuredController();
        }

        @Bean
        ArcArtifactModule emptyArtifacts() {
            return new ArcArtifactModule(List.of(), List.of()) {};
        }

        @Bean
        AsyncIdentityDetailsProvider<String> identityDetails() {
            return new AsyncIdentityDetailsProvider<>() {
                @Override
                public Class<String> getDetailsType() { return String.class; }

                @Override
                public CompletionStage<IdentityDetails<String>> provide(IdentityProviderContext context) {
                    return CompletableFuture.completedFuture(new IdentityDetails<>(true, context.getName()));
                }
            };
        }
    }
}
