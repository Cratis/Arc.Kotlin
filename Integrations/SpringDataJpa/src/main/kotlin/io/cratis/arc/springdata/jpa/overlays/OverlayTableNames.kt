// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springdata.jpa.overlays

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Names the tables, and the databases of rehearsals, the way Chronicle names them.
 *
 * The table of a rehearsal or branch is the production table's name followed by `~` and the suffix. A name that does not
 * fit the database's limit (63 bytes for PostgreSQL, 128 characters otherwise) is clipped and keeps the first 16 hex
 * digits of the SHA-256 of the full name before the suffix: `{clipped}~{hash}~{suffix}`. This is Chronicle's
 * `DatabaseName.WithSuffix`, which names a rehearsal's own database the same way.
 */
public object OverlayTableNames {
    private const val POSTGRESQL_LIMIT = 63
    private const val DEFAULT_LIMIT = 128
    private const val HASH_LENGTH = 16

    /**
     * The name of the table of a rehearsal or branch.
     *
     * @param table The name production has for the table.
     * @param suffix The suffix of the rehearsal or branch.
     * @param postgreSql Whether the database is PostgreSQL, whose names are limited to 63 bytes.
     */
    @JvmStatic
    public fun of(table: String, suffix: String, postgreSql: Boolean): String {
        val suffixed = "$table~$suffix"
        val limit = if (postgreSql) POSTGRESQL_LIMIT else DEFAULT_LIMIT
        if (size(suffixed, postgreSql) <= limit) return suffixed
        val hash = MessageDigest.getInstance("SHA-256").digest(suffixed.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(HASH_LENGTH)
        val tail = "~$hash~$suffix"
        return clip(table, postgreSql, limit - size(tail, postgreSql)) + tail
    }

    private fun size(name: String, postgreSql: Boolean): Int =
        if (postgreSql) name.toByteArray(StandardCharsets.UTF_8).size else name.length

    private fun clip(name: String, postgreSql: Boolean, limit: Int): String {
        val result = StringBuilder()
        var size = 0
        var index = 0
        while (index < name.length) {
            val codePoint = name.codePointAt(index)
            val text = String(Character.toChars(codePoint))
            val next = size(text, postgreSql)
            if (size + next > limit) break
            result.append(text)
            size += next
            index += Character.charCount(codePoint)
        }
        return result.toString()
    }
}
