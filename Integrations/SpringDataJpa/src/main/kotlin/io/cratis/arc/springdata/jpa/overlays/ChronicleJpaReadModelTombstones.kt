// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springdata.jpa.overlays

import io.cratis.arc.rehearsals.readmodels.ReadModelOverlayLayer
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.util.function.Supplier

/**
 * Reads the tombstones Chronicle keeps in its `BranchTombstones` table, with the event store data of a rehearsal or
 * branch, not in the read model database:
 *
 * - a rehearsal: `BranchTombstones` in a database of its own, the namespace's database name followed by `~{rehearsal}`;
 * - a branch of production: `BranchTombstones~{branch}` in the namespace's database;
 * - a branch of a rehearsal: `BranchTombstones~{branch}` in the rehearsal's database.
 *
 * Chronicle names a namespace's database after the database it is configured with: `{database}+es+{event store}+{namespace}`.
 * A name too long for the database is clipped the way [OverlayTableNames] describes. Until Chronicle creates the
 * database or table of a rehearsal or branch, nothing has been removed.
 *
 * @param connections Opens a connection to a database by its name.
 * @param database The database Chronicle is configured to store its data in.
 * @param eventStore The name of the event store.
 * @param namespace The namespace production works in: the tenant, or `Default`.
 * @param postgreSql Whether Chronicle stores its data in PostgreSQL; otherwise SQL Server naming and quoting apply.
 */
public class ChronicleJpaReadModelTombstones @JvmOverloads constructor(
    private val connections: DatabaseConnections,
    private val database: String,
    private val eventStore: String,
    private val namespace: Supplier<String> = Supplier { DEFAULT_NAMESPACE },
    private val postgreSql: Boolean = true
) : JpaReadModelTombstones {
    /** Opens a connection to a database by its name. */
    public fun interface DatabaseConnections {
        /** Opens a connection to [database]. */
        @Throws(SQLException::class)
        public fun open(database: String): Connection
    }

    override fun removed(layer: ReadModelOverlayLayer, table: String): Collection<String> {
        val databaseName = databaseFor(layer)
        val tombstones = tableFor(layer)
        val (open, close) = if (postgreSql) "\"" to "\"" else "[" to "]"
        return try {
            connections.open(databaseName).use { connection ->
                connection.prepareStatement(
                    "SELECT ${open}Key$close FROM $open$tombstones$close WHERE ${open}Suffix$close = ? AND ${open}Container$close = ?"
                ).use { statement ->
                    statement.setString(1, layer.suffix)
                    statement.setString(2, table)
                    statement.executeQuery().use { result ->
                        buildList { while (result.next()) add(result.getString(1)) }
                    }
                }
            }
        } catch (exception: SQLException) {
            if (isMissing(exception)) emptyList() else throw exception
        }
    }

    /** The name of the database the tombstones of [layer] are kept in. */
    public fun databaseFor(layer: ReadModelOverlayLayer): String {
        val namespaceDatabase = "$database+es+$eventStore+${namespace.get()}"
        return layer.rehearsal?.let { OverlayTableNames.of(namespaceDatabase, it, postgreSql) } ?: namespaceDatabase
    }

    /** The name of the table the tombstones of [layer] are kept in: `BranchTombstones`, or `BranchTombstones~{branch}`. */
    public fun tableFor(layer: ReadModelOverlayLayer): String =
        layer.branch?.let { OverlayTableNames.of(TABLE_NAME, it, postgreSql) } ?: TABLE_NAME

    private fun isMissing(exception: SQLException): Boolean =
        exception.sqlState in MISSING_STATES || exception.errorCode in MISSING_SQL_SERVER_ERRORS

    public companion object {
        /** The name of the table Chronicle keeps the tombstones in. */
        public const val TABLE_NAME: String = "BranchTombstones"

        /** The name of Chronicle's default namespace. */
        public const val DEFAULT_NAMESPACE: String = "Default"

        private val MISSING_STATES = setOf("3D000", "42P01")
        private val MISSING_SQL_SERVER_ERRORS = setOf(4060, 208)

        /**
         * Tombstones Chronicle keeps in PostgreSQL, reached with [DriverManager].
         *
         * @param serverUrl The JDBC URL of the server, without a database: `jdbc:postgresql://host:5432`.
         * @param database The database Chronicle is configured to store its data in.
         * @param eventStore The name of the event store.
         * @param username The user to connect as.
         * @param password The password of the user.
         * @param namespace The namespace production works in: the tenant, or `Default`.
         */
        @JvmStatic
        @JvmOverloads
        public fun postgreSql(
            serverUrl: String,
            database: String,
            eventStore: String,
            username: String,
            password: String,
            namespace: Supplier<String> = Supplier { DEFAULT_NAMESPACE }
        ): ChronicleJpaReadModelTombstones = ChronicleJpaReadModelTombstones(
            DatabaseConnections { name ->
                // The driver URL-decodes the database name, so '+' must travel as %2B.
                val encoded = URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20")
                DriverManager.getConnection("${serverUrl.trimEnd('/')}/$encoded", username, password)
            },
            database,
            eventStore,
            namespace,
            postgreSql = true
        )
    }
}
