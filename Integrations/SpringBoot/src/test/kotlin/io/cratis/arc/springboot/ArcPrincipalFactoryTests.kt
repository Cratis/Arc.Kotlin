// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.authorization.AuthorizationEvaluator
import io.cratis.arc.authorization.ConcurrentAuthorizationPolicyRegistry
import io.cratis.arc.metadata.AuthorizationMetadata
import io.cratis.arc.metadata.CommandDescriptor
import java.security.Principal
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.authority.SimpleGrantedAuthority

internal class ArcPrincipalFactoryTests {
    @ParameterizedTest
    @CsvSource("false, false", "true, false", "false, true")
    fun `an authenticated servlet caller does not hold a reserved command role`(spring: Boolean, captured: Boolean) {
        val lookups = mutableListOf<String>()
        val request = object : MockHttpServletRequest() {
            override fun isUserInRole(role: String): Boolean {
                lookups += role
                return role == "Reader"
            }
        }
        request.userPrincipal = if (spring) {
            UsernamePasswordAuthenticationToken.authenticated("alice", "credentials", emptyList())
        } else {
            Principal { "alice" }
        }
        if (captured) {
            request.setAttribute(ArcAuthenticationAttributes.PRINCIPAL, ArcPrincipal("alice", true, setOf("*", "**")))
        }
        val factory = if (spring) SpringSecurityArcPrincipalFactory() else ServletArcPrincipalFactory()
        val descriptor = CommandDescriptor("ReadNote", "notes.ReadNote", authorization = AuthorizationMetadata(roles = listOf("**")))

        val principal = factory.create(request, descriptor.authorization.roles + listOf(" * ", "\u00a0", "Reader"))
        val evaluator = AuthorizationEvaluator(ConcurrentAuthorizationPolicyRegistry())
        val decision = runBlocking { evaluator.evaluate(descriptor.authorization, principal) }

        assertTrue(principal.isAuthenticated)
        assertFalse(decision.isAuthorized)
        assertEquals(setOf("Reader"), principal.roles)
        assertEquals(listOf("Reader"), lookups)
    }

    @Test
    fun `spring authorities contribute ordinary roles but not reserved roles`() {
        val request = MockHttpServletRequest()
        request.userPrincipal = UsernamePasswordAuthenticationToken.authenticated(
            "alice",
            "credentials",
            listOf("*", "**", "ROLE_*", "ROLE_**", "ROLE_\u00a0**\u00a0", "ROLE_Reader").map(::SimpleGrantedAuthority)
        )

        val principal = SpringSecurityArcPrincipalFactory().create(request, emptyList())

        assertEquals(setOf("Reader"), principal.roles)
    }

    @Test
    fun `security authorities without a string representation are ignored`() {
        val request = MockHttpServletRequest()
        request.userPrincipal = UsernamePasswordAuthenticationToken.authenticated(
            "alice",
            "credentials",
            listOf(GrantedAuthority { null }, SimpleGrantedAuthority("ROLE_admin"))
        )

        val principal = SpringSecurityArcPrincipalFactory().create(request, emptyList())

        assertEquals("alice", principal.name)
        assertEquals(setOf("admin"), principal.roles)
    }
}
