// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

import java.security.MessageDigest

/**
 * The ordered entries availability overrides are encoded against, and their version.
 *
 * The entries are the declared audiences sorted ordinal and prefixed `audience:`, followed by every module, feature and
 * slice path sorted ordinal and prefixed `part:`. The version is the first 16 lowercase hexadecimal characters of the
 * SHA-256 of the entries joined by a line feed, encoded as UTF-8.
 */
public class AvailabilityOverrideManifest private constructor(
    /** The entries, in the order the bits are packed. */
    public val entries: List<String>,
    /** The manifest version. */
    public val version: String
) {
    override fun equals(other: Any?): Boolean = other is AvailabilityOverrideManifest && other.entries == entries

    override fun hashCode(): Int = entries.hashCode()

    override fun toString(): String = "$version $entries"

    public companion object {
        /** The prefix of an audience entry. */
        public const val AUDIENCE_PREFIX: String = "audience:"

        /** The prefix of a part path entry. */
        public const val PART_PREFIX: String = "part:"

        /** The manifest of an application that declares nothing. */
        @JvmField
        public val EMPTY: AvailabilityOverrideManifest = from(emptyList(), emptyList())

        /** The manifest of the [audiences] and the `/`-separated [partPaths]. */
        @JvmStatic
        public fun from(audiences: Collection<String>, partPaths: Collection<String>): AvailabilityOverrideManifest {
            val entries = audiences.distinct().sorted().map { AUDIENCE_PREFIX + it } +
                partPaths.distinct().sorted().map { PART_PREFIX + it }
            val hash = MessageDigest.getInstance("SHA-256").digest(entries.joinToString("\n").toByteArray(Charsets.UTF_8))
            val version = hash.joinToString("") { "%02x".format(it.toInt() and 0xff) }.substring(0, 16)
            return AvailabilityOverrideManifest(entries, version)
        }
    }
}
