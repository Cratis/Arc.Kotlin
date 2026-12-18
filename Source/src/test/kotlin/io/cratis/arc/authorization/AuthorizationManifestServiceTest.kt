// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.authorization

import io.cratis.arc.commands.CommandContext
import io.cratis.arc.commands.CommandHandler
import io.cratis.arc.commands.ConcurrentCommandHandlerRegistry
import io.cratis.arc.introspection.DefaultIntrospectionService
import io.cratis.arc.metadata.ApiEndpointOptions
import io.cratis.arc.metadata.AuthorizationMetadata
import io.cratis.arc.metadata.CommandDescriptor
import io.cratis.arc.queries.ConcurrentQueryPerformerRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

internal class AuthorizationManifestServiceTest {
    class Reader : Role("Reads the workspace")

    class Maintainer : Role("Runs the workspace", listOf(Reader::class), operatorOnly = true)

    @RoleName("auditor-v1")
    class Auditor : Role()

    @SystemOwnerRole
    class Support : Role("Helps customers")

    private val commands = ConcurrentCommandHandlerRegistry()

    private fun service(vararg roles: Role, segmentsToSkipForRoute: Int = 0) =
        AuthorizationManifestService(
            DefaultIntrospectionService(
                commands,
                ConcurrentQueryPerformerRegistry(),
                ApiEndpointOptions(segmentsToSkipForRoute = segmentsToSkipForRoute),
            )
        ) { roles.toList() }

    private fun command(type: Class<*>, name: String, authorization: AuthorizationMetadata) {
        commands.register(
            object : CommandHandler {
                override val commandType: Class<*> = type
                override val metadata = CommandDescriptor(
                    name,
                    type.name,
                    location = type.packageName.split('.'),
                    authorization = authorization,
                )
                override suspend fun invoke(context: CommandContext): Any? = null
            }
        )
    }

    @Test
    fun `a role names itself by its class or by its pinned name`() {
        assertEquals("Maintainer", Maintainer().name)
        assertEquals("auditor-v1", Auditor().name)
    }

    @Test
    fun `a role says what it carries by name, in order`() {
        val declaration = Maintainer().declaration()

        assertEquals(RoleDeclaration("Maintainer", "Runs the workspace", listOf("Reader"), true), declaration)
    }

    @Test
    fun `a role for the system owner says so, and no other role does`() {
        val manifest = service(Support(), Maintainer()).manifest()

        assertTrue(manifest.roles.first { it.name == "Support" }.systemOwner)
        assertFalse(manifest.roles.first { it.name == "Maintainer" }.systemOwner)
    }

    @Test
    fun `declared roles are listed beside every role an operation names, by name`() {
        command(Any::class.java, "Rename", AuthorizationMetadata(roles = listOf("Maintainer, Contributor")))

        val manifest = service(Maintainer(), Auditor()).manifest()

        assertEquals(listOf("Contributor", "Maintainer", "auditor-v1"), manifest.roles.map { it.name })
        assertEquals("Runs the workspace", manifest.roles.first { it.name == "Maintainer" }.description)
        assertEquals("", manifest.roles.first { it.name == "Contributor" }.description)
        assertTrue(manifest.roles.first { it.name == "Maintainer" }.operatorOnly)
    }

    @Test
    fun `an operation says what it requires`() {
        command(Any::class.java, "Rename", AuthorizationMetadata(policy = "Finance", roles = listOf("Maintainer")))
        command(String::class.java, "Open", AuthorizationMetadata(allowAnonymous = true))

        val operations = service().manifest().operations

        assertEquals(listOf("java.lang.Object", "java.lang.String"), operations.map { it.name })
        assertEquals(listOf("Finance"), operations.first().policies)
        assertEquals(listOf("Maintainer"), operations.first().roles)
        assertTrue(operations.last().allowsAnonymous)
        assertFalse(operations.first().allowsAnonymous)
    }

    @ParameterizedTest
    @ValueSource(ints = [0, 1, 2])
    fun `commands with the same name keep distinct full type names when route segments are skipped`(segmentsToSkipForRoute: Int) {
        command(java.sql.Date::class.java, "Date", AuthorizationMetadata(roles = listOf("Maintainer")))
        command(java.util.Date::class.java, "Date", AuthorizationMetadata(allowAnonymous = true))

        val operations = service(segmentsToSkipForRoute = segmentsToSkipForRoute).manifest().operations

        assertEquals(listOf("java.sql.Date", "java.util.Date"), operations.map { it.name })
        assertEquals(listOf("Maintainer"), operations.first().roles)
        assertTrue(operations.last().allowsAnonymous)
    }

    @Test
    fun `one role declared twice differently is refused`() {
        assertThrows(IllegalArgumentException::class.java) { service(Twin("One"), Twin("Two")).manifest() }
    }

    class Twin(description: String) : Role(description)
}
