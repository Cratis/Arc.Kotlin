// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.authorization

import io.cratis.arc.introspection.IntrospectionService

/**
 * What one command or query requires.
 *
 * @property kind `Command` or `Query`.
 * @property name The fully qualified name of the operation.
 * @property roles The roles it names, in ordinal order.
 * @property policies The policies it names.
 * @property scopes The scopes it requires.
 * @property allowsAnonymous Whether it allows callers that are not signed in.
 */
public data class OperationAuthorization(
    val kind: String,
    val name: String,
    val roles: List<String>,
    val policies: List<String>,
    val scopes: List<String>,
    val allowsAnonymous: Boolean
)

/**
 * What `GET /.cratis/authorization` answers, the same shape as Arc on .NET, Python, Go, Elixir and TypeScript.
 *
 * @property roles The declared roles and every role an operation names, ordered by name.
 * @property operations The commands and queries, ordered by kind and name.
 */
public data class AuthorizationManifest(val roles: List<RoleDeclaration>, val operations: List<OperationAuthorization>)

/** Builds the [AuthorizationManifest] of an application from its declared [Role]s and its registered commands and queries. */
public class AuthorizationManifestService(
    private val introspection: IntrospectionService,
    private val declared: () -> List<Role> = { emptyList() }
) {
    /** The manifest as of now. A self-carried role or conflicting declarations throw. */
    public fun manifest(): AuthorizationManifest {
        val roles = linkedMapOf<String, RoleDeclaration>()
        declared().map(Role::declaration).forEach { declaration ->
            require(declaration.name !in declaration.carries) { "The role '${declaration.name}' carries itself." }
            val existing = roles[declaration.name]
            require(existing == null || existing == declaration) {
                "The role '${declaration.name}' is declared more than once with different descriptions, carried roles or operator restriction."
            }
            roles[declaration.name] = declaration
        }
        val commands = introspection.commands.map { command ->
            val name = if (command.namespace.isEmpty()) command.name else "${command.namespace}.${command.name}"
            operation(COMMAND, name, command.authorization)
        }
        val queries = introspection.queries.map { query -> operation(QUERY, query.fullyQualifiedName, query.authorization) }
        val operations = (commands + queries).sortedWith(compareBy<OperationAuthorization>({ it.kind }, { it.name }))
        operations.flatMap { it.roles }.forEach { roles.getOrPut(it) { RoleDeclaration(it) } }
        return AuthorizationManifest(roles.values.sortedBy(RoleDeclaration::name), operations)
    }

    private fun operation(kind: String, name: String, authorization: io.cratis.arc.metadata.AuthorizationMetadata) =
        OperationAuthorization(
            kind,
            name,
            authorization.roles.flatMap { it.split(',') }.map(String::trim).filter(String::isNotEmpty).distinct().sorted(),
            listOfNotNull(authorization.policy?.takeIf(String::isNotBlank)),
            emptyList(),
            authorization.allowAnonymous
        )

    private companion object {
        const val COMMAND = "Command"
        const val QUERY = "Query"
    }
}
