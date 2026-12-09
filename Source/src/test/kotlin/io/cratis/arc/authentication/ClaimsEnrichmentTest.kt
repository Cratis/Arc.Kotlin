// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.authentication

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.identity.IdentityClaim
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class ClaimsEnrichmentTest {
    private val credential = ArcPrincipal(
        name = "Ada",
        isAuthenticated = true,
        roles = setOf("Viewer"),
        id = "ada",
        claims = listOf(IdentityClaim("tenant", "north"))
    )
    private val handler = AuthenticationHandler { AuthenticationResult.succeeded(credential) }
    private val context = AuthenticationRequestContext()

    private fun grants(vararg roles: String) = RolesProvider { _, _ -> RolesResult.provided(roles.toList()) }

    @Test
    fun `a roles provider adds its roles to those the credential carried without duplicates`() = runBlocking {
        val authentication = DefaultAuthentication(listOf(handler), rolesProviders = listOf(grants("Editor", "Viewer")))

        val principal = authentication.handleAuthentication(context).principal!!

        assertEquals(listOf("Viewer", "Editor"), principal.roles.toList())
        assertEquals("ada", principal.id)
        assertEquals(credential.claims.map { it.type }, principal.claims.map { it.type })
    }

    @Test
    fun `transformations run in order and then providers each seeing the ones before`() = runBlocking {
        val seen = mutableListOf<List<String>>()
        val authentication = DefaultAuthentication(
            listOf(handler),
            listOf(
                ClaimsTransformation { principal, _ ->
                    ClaimsTransformationResult.succeeded(ArcPrincipal(principal.name, true, principal.roles + "FromTransformation", principal.id))
                }
            ),
            listOf(
                RolesProvider { principal, _ -> seen += principal.roles.toList(); RolesResult.provided(listOf("Editor")) },
                RolesProvider { principal, _ -> seen += principal.roles.toList(); RolesResult.provided(listOf("Admin")) }
            )
        )

        val principal = authentication.handleAuthentication(context).principal!!

        assertEquals(listOf("Viewer", "FromTransformation"), seen[0])
        assertEquals(listOf("Viewer", "FromTransformation", "Editor"), seen[1])
        assertEquals(listOf("Viewer", "FromTransformation", "Editor", "Admin"), principal.roles.toList())
    }

    @Test
    fun `roles that cannot be determined fail the request rather than continue with fewer`() = runBlocking {
        val authentication = DefaultAuthentication(
            listOf(handler),
            rolesProviders = listOf(RolesProvider { _, _ -> RolesResult.failed(AuthenticationFailureReason.of("access unavailable")) })
        )

        val result = authentication.handleAuthentication(context)

        assertFalse(result.isAuthenticated)
        assertEquals("access unavailable", result.failure!!.reason.value())
    }

    @Test
    fun `a transformation that returns a principal that is not authenticated fails the request`() = runBlocking {
        val authentication = DefaultAuthentication(
            listOf(handler),
            listOf(ClaimsTransformation { _, _ -> ClaimsTransformationResult.succeeded(ArcPrincipal.anonymous()) })
        )

        val result = authentication.handleAuthentication(context)

        assertFalse(result.isAuthenticated)
        assertTrue(result.failure != null)
    }

    @Test
    fun `nothing runs for an anonymous caller`() = runBlocking {
        var called = false
        val authentication = DefaultAuthentication(
            listOf(AuthenticationHandler { AuthenticationResult.ANONYMOUS }),
            listOf(ClaimsTransformation { principal, _ -> called = true; ClaimsTransformationResult.succeeded(principal) }),
            listOf(RolesProvider { _, _ -> called = true; RolesResult.provided(listOf("Admin")) })
        )

        val result = authentication.handleAuthentication(context)

        assertSame(AuthenticationResult.ANONYMOUS, result)
        assertFalse(called)
    }

    @Test
    fun `without steps the handler's result is returned as it is`() = runBlocking {
        val result = AuthenticationResult.succeeded(credential)

        val returned = DefaultAuthentication(listOf(AuthenticationHandler { result })).handleAuthentication(context)

        assertSame(result, returned)
        assertNull(returned.failure)
    }
}
