// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springdata.jpa.overlays

/**
 * A table as an overlay reads it.
 *
 * @param name The name production has for the table.
 * @param schema The schema of the table, if any.
 * @param columns The names of the columns, in the order production has them.
 * @param keyColumns The names of the primary key columns.
 * @param hasLastHandledEventSequenceNumber Whether the table has the column Chronicle keeps the sequence number of the
 *   last event an instance handled in, which a branch of production reads production at its fork point by.
 */
public data class OverlayTable @JvmOverloads constructor(
    val name: String,
    val schema: String?,
    val columns: List<String>,
    val keyColumns: List<String>,
    val hasLastHandledEventSequenceNumber: Boolean = false
)
