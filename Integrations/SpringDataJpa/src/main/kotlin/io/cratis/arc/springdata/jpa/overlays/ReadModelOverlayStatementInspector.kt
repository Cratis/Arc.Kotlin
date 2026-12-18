// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springdata.jpa.overlays

import io.cratis.arc.rehearsals.readmodels.ReadModelOverlay
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlayKeys
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlays
import java.math.BigDecimal
import java.sql.Connection
import java.sql.DatabaseMetaData
import java.sql.Types
import java.util.UUID
import java.util.function.BiFunction
import java.util.function.Supplier
import javax.sql.DataSource
import org.hibernate.resource.jdbc.spi.StatementInspector
import org.springframework.jdbc.datasource.DataSourceUtils

/**
 * A Hibernate [StatementInspector] that makes queries in a rehearsal or branch read the rehearsal's or branch's rows on
 * top of production's.
 *
 * Outside production, every table a query reads from (`FROM` or `JOIN`) is replaced by a derived table that reads it
 * through the overlay of the current work, [ReadModelOverlays.current]; see [OverlaySql]. The query's filter, sort,
 * offset and limit, and counts, then apply to the overlaid rows. Statements that write are left alone: they always work
 * on production's tables, Chronicle writes the read models of a rehearsal or branch itself.
 *
 * Chronicle creates the table of a rehearsal or branch the first time it projects into it. Before each query in a
 * rehearsal or branch the inspector asks the database, using the Spring transaction's connection when bound to
 * [dataSource], which of the tables exist, which columns the production table has and which its key is, and reads only
 * the layers that exist. A table without a primary key
 * cannot be overlaid and is read from production. A branch of production reads production at its fork point when the
 * table has Chronicle's `__lastHandledEventSequenceNumber` column.
 *
 * The instances a rehearsal or branch removed are hidden by their key, read from [tombstones]. Chronicle records the
 * key of an instance with a composite key in its canonical encoding, which it also keeps in the `__compositeKey` column
 * of the row; when every table read has that column, such an instance is matched on it.
 *
 * Every statement Hibernate prepares passes through the inspector, including native queries. Lookups that fail make the
 * query fail rather than read production. A query that locks rows (`FOR UPDATE`) cannot be overlaid by most databases.
 *
 * Register it with the `hibernate.session_factory.statement_inspector` property; the Arc Spring Data JPA
 * auto-configuration does this for the application's entity manager factory.
 *
 * @param dataSource The data source of the read model database, for the lookups.
 * @param tombstones Where the instances a rehearsal or branch removed are recorded.
 * @param overlay The overlay of the current work.
 */
public class ReadModelOverlayStatementInspector @JvmOverloads constructor(
    private val dataSource: DataSource,
    private val tombstones: JpaReadModelTombstones = JpaReadModelTombstones.NONE,
    private val overlay: Supplier<ReadModelOverlay> = Supplier { ReadModelOverlays.current() }
) : StatementInspector {
    override fun inspect(sql: String): String {
        val current = overlay.get()
        if (current.isProduction || !isQuery(sql)) return sql
        val references = TABLE_REFERENCE.findAll(sql).toList()
        if (references.isEmpty()) return sql
        return try {
            val connection = DataSourceUtils.doGetConnection(dataSource)
            AutoCloseable { DataSourceUtils.doReleaseConnection(connection, dataSource) }.use {
                rewrite(sql, references, current, connection)
            }
        } catch (exception: java.sql.SQLException) {
            throw IllegalStateException("The query could not be read through the read model overlay '$current'.", exception)
        }
    }

    private fun rewrite(sql: String, references: List<MatchResult>, overlay: ReadModelOverlay, connection: Connection): String {
        val metaData = connection.metaData
        val catalog = connection.catalog
        val defaultSchema = runCatching { connection.schema }.getOrNull()
        val quote = metaData.identifierQuoteString.trim().ifEmpty { "\"" }
        val postgreSql = metaData.databaseProductName.contains("PostgreSQL", ignoreCase = true)
        val delimit = BiFunction<String, String?, String> { name, schema ->
            val quoted = "$quote${name.replace(quote, quote + quote)}$quote"
            if (schema == null) quoted else "$quote${schema.replace(quote, quote + quote)}$quote.$quoted"
        }
        val lookup = Lookup(metaData, catalog, defaultSchema)
        val derived = HashMap<String, String>()
        for (reference in references.map { it.groupValues[1] }.distinct()) {
            val (schema, name) = lookup.identifier(reference)
            val table = lookup.table(schema, name) ?: continue
            if (table.keyColumns.isEmpty()) continue
            val layerNames = overlay.layers.map { OverlayTableNames.of(table.name, it.suffix, postgreSql) }
            val existing = layerNames.map { layer -> layer.takeIf { lookup.exists(table.schema, it) } }
            val removedKeys = overlay.layers.map { tombstones.removed(it, table.name) }
            val compositeKeys = removedKeys.any { keys -> keys.any(ReadModelOverlayKeys::isCompositeKey) } &&
                (listOf(table.name) + existing.filterNotNull()).all { lookup.hasColumn(table.schema, it, OverlaySql.COMPOSITE_KEY_COLUMN) }
            val removed = removedKeys.map { keys -> keys.mapNotNull { key -> removedKey(table, lookup, key, compositeKeys) } }
            if (existing.all { it == null } && removed.all(List<*>::isEmpty) && (overlay.forkPoint == null || !table.hasLastHandledEventSequenceNumber)) {
                continue
            }
            derived[reference] = OverlaySql.derivedTable(table, existing, removed, overlay.forkPoint, delimit)
        }
        if (derived.isEmpty()) return sql
        return TABLE_REFERENCE.replace(sql) { match -> derived[match.groupValues[1]]?.let { match.value.replace(match.groupValues[1], it) } ?: match.value }
    }

    private fun removedKey(table: OverlayTable, lookup: Lookup, key: String, compositeKeys: Boolean): OverlayRemovedKey? {
        if (ReadModelOverlayKeys.isCompositeKey(key)) {
            return if (compositeKeys) OverlayRemovedKey(OverlaySql.COMPOSITE_KEY_COLUMN, stringLiteral(key)) else null
        }
        if (table.keyColumns.size != 1) return null
        val column = table.keyColumns.single()
        return literal(lookup.typeOf(table, column), key)?.let { OverlayRemovedKey(column, it) }
    }

    private fun literal(type: ColumnType?, key: String): String? = when {
        type == null -> stringLiteral(key)
        type.jdbcType in NUMERIC_TYPES -> key.toBigDecimalOrNull()?.let(BigDecimal::toPlainString)
        type.name.equals("uuid", ignoreCase = true) || type.name.equals("uniqueidentifier", ignoreCase = true) ->
            runCatching { UUID.fromString(key) }.getOrNull()?.let { stringLiteral(it.toString()) }
        else -> stringLiteral(key)
    }

    private fun stringLiteral(value: String) = "'${value.replace("'", "''")}'"

    private class ColumnType(val jdbcType: Int, val name: String)

    /** Reads what the database has, for one query. */
    private class Lookup(private val metaData: DatabaseMetaData, private val catalog: String?, private val defaultSchema: String?) {
        private val tables = HashMap<Pair<String?, String>, OverlayTable?>()
        private val types = HashMap<Pair<String, String>, ColumnType?>()

        fun identifier(reference: String): Pair<String?, String> {
            val parts = IDENTIFIER_PART.findAll(reference).map { it.value }.toList()
            val normalized = parts.map(::normalize)
            return if (normalized.size == 1) null to normalized[0] else normalized[0] to normalized[1]
        }

        fun table(schema: String?, name: String): OverlayTable? = tables.getOrPut(schema to name) {
            val resolvedSchema = schema ?: defaultSchema
            val columns = ArrayList<String>()
            var lastHandled = false
            metaData.getColumns(catalog, escape(resolvedSchema), escape(name), null).use { result ->
                while (result.next()) {
                    if (result.getString("TABLE_NAME") != name) continue
                    val column = result.getString("COLUMN_NAME")
                    columns += column
                    types[name to column] = ColumnType(result.getInt("DATA_TYPE"), result.getString("TYPE_NAME").orEmpty())
                    if (column == OverlaySql.LAST_HANDLED_EVENT_SEQUENCE_NUMBER_COLUMN) lastHandled = true
                }
            }
            if (columns.isEmpty()) return@getOrPut null
            val keys = sortedMapOf<Int, String>()
            metaData.getPrimaryKeys(catalog, resolvedSchema, name).use { result ->
                while (result.next()) keys[result.getInt("KEY_SEQ")] = result.getString("COLUMN_NAME")
            }
            OverlayTable(name, schema, columns, keys.values.toList(), lastHandled)
        }

        fun exists(schema: String?, name: String): Boolean =
            metaData.getTables(catalog, escape(schema ?: defaultSchema), escape(name), null).use { result ->
                var found = false
                while (result.next()) if (result.getString("TABLE_NAME") == name) found = true
                found
            }

        fun hasColumn(schema: String?, table: String, column: String): Boolean =
            metaData.getColumns(catalog, escape(schema ?: defaultSchema), escape(table), escape(column)).use { result ->
                var found = false
                while (result.next()) if (result.getString("TABLE_NAME") == table && result.getString("COLUMN_NAME") == column) found = true
                found
            }

        fun typeOf(table: OverlayTable, column: String): ColumnType? = types[table.name to column]

        private fun normalize(part: String): String = when {
            part.length > 1 && (part.startsWith('"') || part.startsWith('`')) -> part.substring(1, part.length - 1)
            part.startsWith('[') -> part.substring(1, part.length - 1)
            metaData.storesLowerCaseIdentifiers() -> part.lowercase()
            metaData.storesUpperCaseIdentifiers() -> part.uppercase()
            else -> part
        }

        private fun escape(value: String?): String? {
            val escape = metaData.searchStringEscape ?: return value
            return value?.replace(escape, escape + escape)?.replace("_", "${escape}_")?.replace("%", "$escape%")
        }
    }

    private companion object {
        private const val IDENTIFIER = """(?:"[^"]+"|`[^`]+`|\[[^\]]+]|[A-Za-z_][A-Za-z0-9_$]*)"""
        val TABLE_REFERENCE = Regex("""(?<=\b(?:from|join)\s)\s*($IDENTIFIER(?:\.$IDENTIFIER)?)(?=\s|\)|,|$)""", RegexOption.IGNORE_CASE)
        val IDENTIFIER_PART = Regex(IDENTIFIER)
        val QUERY_START = Regex("""^\s*(?:/\*.*?\*/\s*)*(?:select|with)\b""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val NUMERIC_TYPES = setOf(
            Types.BIGINT, Types.INTEGER, Types.SMALLINT, Types.TINYINT, Types.NUMERIC, Types.DECIMAL, Types.DOUBLE, Types.FLOAT, Types.REAL
        )

        fun isQuery(sql: String) = QUERY_START.containsMatchIn(sql)
    }
}
