// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springdata.jpa.overlays

import java.util.function.BiFunction

/**
 * Builds the SQL that reads a table through a read model overlay.
 *
 * The result is a derived table that stands in for the production table in a query. Each layer is read with
 * `UNION ALL`, nearest first: a row of a layer is read when no nearer layer has a row with the same key (`NOT EXISTS`)
 * and no nearer layer removed it. Production's rows are read the same way, and, for a branch of production, only as they
 * were at the fork point. The query's own filter, sort, offset and limit then apply to the derived table, so they see the
 * rows the rehearsal or branch has, and pages and counts are those of the overlaid table.
 */
public object OverlaySql {
    /** The column Chronicle keeps the sequence number of the last event an instance handled in. */
    public const val LAST_HANDLED_EVENT_SEQUENCE_NUMBER_COLUMN: String = "__lastHandledEventSequenceNumber"

    /** The column Chronicle keeps the canonical encoding of a composite key in. */
    public const val COMPOSITE_KEY_COLUMN: String = "__compositeKey"

    private const val ROW_ALIAS = "__cratis_overlay_row"
    private const val NEARER_ALIAS = "__cratis_overlay_nearer"

    /**
     * Builds the derived table.
     *
     * @param table The table.
     * @param layers The physical name of the table of each layer, nearest first; `null` for a layer that has no table yet.
     * @param removed The instances each layer removed, nearest layer first.
     * @param forkPoint The sequence number production is read at, for a branch of production.
     * @param delimit Delimits an identifier with an optional schema, as the database does.
     * @return The derived table, in parentheses.
     */
    @JvmStatic
    public fun derivedTable(
        table: OverlayTable,
        layers: List<String?>,
        removed: List<Collection<OverlayRemovedKey>>,
        forkPoint: Long?,
        delimit: BiFunction<String, String?, String>
    ): String {
        val row = delimit.apply(ROW_ALIAS, null)
        val columns = table.columns.joinToString(", ") { "$row.${delimit.apply(it, null)}" }
        val selects = ArrayList<String>()
        for ((layer, name) in layers.withIndex()) {
            if (name == null) continue
            selects += select(table, columns, delimit.apply(name, table.schema), layers.take(layer).filterNotNull(), removed.take(layer).flatten(), null, delimit)
        }
        val fork = forkPoint.takeIf { table.hasLastHandledEventSequenceNumber }
        selects += select(table, columns, delimit.apply(table.name, table.schema), layers.filterNotNull(), removed.flatten(), fork, delimit)
        return "(${selects.joinToString(" UNION ALL ")})"
    }

    private fun select(
        table: OverlayTable,
        columns: String,
        source: String,
        nearer: List<String>,
        removed: List<OverlayRemovedKey>,
        forkPoint: Long?,
        delimit: BiFunction<String, String?, String>
    ): String {
        val row = delimit.apply(ROW_ALIAS, null)
        val conditions = ArrayList<String>()
        for (layer in nearer) {
            val near = delimit.apply(NEARER_ALIAS, null)
            val matches = table.keyColumns.joinToString(" AND ") { "$near.${delimit.apply(it, null)} = $row.${delimit.apply(it, null)}" }
            conditions += "NOT EXISTS (SELECT 1 FROM ${delimit.apply(layer, table.schema)} AS $near WHERE $matches)"
        }
        for ((column, keys) in removed.distinct().groupBy(OverlayRemovedKey::column)) {
            // A row without the column's value, such as one Chronicle has not stamped with its composite key yet, was not removed.
            val qualified = "$row.${delimit.apply(column, null)}"
            conditions += "($qualified IS NULL OR $qualified NOT IN (${keys.joinToString(", ") { it.value }}))"
        }
        if (forkPoint != null) {
            val qualified = "$row.${delimit.apply(LAST_HANDLED_EVENT_SEQUENCE_NUMBER_COLUMN, null)}"
            conditions += "($qualified IS NULL OR $qualified <= $forkPoint)"
        }
        val select = "SELECT $columns FROM $source AS $row"
        return if (conditions.isEmpty()) select else "$select WHERE ${conditions.joinToString(" AND ")}"
    }
}
