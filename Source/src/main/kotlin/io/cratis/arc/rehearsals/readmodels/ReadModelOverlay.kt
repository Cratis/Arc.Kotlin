// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals.readmodels

import io.cratis.arc.rehearsals.RehearsalName
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Collections

/**
 * What a query reads read models through: the read models of a rehearsal or branch on top of production's.
 *
 * Chronicle keeps the read models of a rehearsal or branch next to production's, in the same database, named with a
 * suffix: `{name}~{suffix}`. The suffix of a rehearsal is its lowercased name, that of a branch ten characters of
 * lowercase base32 derived from its identifier, and a branch of a rehearsal combines both. What a layer removed is kept
 * with its event store data; see [ReadModelOverlayLayer].
 *
 * An instance a layer has is read from it; one it removed is hidden from the layers below, and the rest is read from the
 * layer below. A branch of production reads production as it was at its fork point.
 *
 * @param layers The layers above production, nearest first. Empty for production.
 * @param forkPoint The sequence number production is read at, for a branch of production; `null` reads production as it
 *   is now.
 */
public class ReadModelOverlay @JvmOverloads constructor(
    layers: List<ReadModelOverlayLayer>,
    public val forkPoint: Long? = null
) {
    /** The layers above production, nearest first. Empty for production. */
    public val layers: List<ReadModelOverlayLayer> = Collections.unmodifiableList(ArrayList(layers))

    init {
        require(forkPoint == null || forkPoint >= 0) { "The fork point of a read model overlay cannot be negative." }
    }

    /** Whether this reads production only. */
    @get:JvmName("isProduction")
    public val isProduction: Boolean get() = layers.isEmpty()

    /** The suffixes the read models of the layers are named with, nearest first. */
    public val suffixes: List<String> get() = layers.map(ReadModelOverlayLayer::suffix)

    /**
     * Applies the suffix of a layer to a physical name.
     *
     * @param name The name production has.
     * @param layer The index of the layer, nearest first.
     * @return The name followed by the separator and the suffix of the layer.
     */
    public fun apply(name: String, layer: Int): String = "$name$SEPARATOR${layers[layer].suffix}"

    override fun equals(other: Any?): Boolean = other is ReadModelOverlay && forkPoint == other.forkPoint && layers == other.layers

    override fun hashCode(): Int = 31 * layers.hashCode() + (forkPoint?.hashCode() ?: 0)

    override fun toString(): String =
        if (isProduction) "production" else suffixes.joinToString(" > ") + (forkPoint?.let { " @ $it" } ?: "")

    public companion object {
        /** The character that joins a physical name and its suffix. */
        public const val SEPARATOR: Char = '~'

        /** The number of characters in a branch suffix. */
        public const val BRANCH_SUFFIX_LENGTH: Int = 10

        private const val BASE32_ALPHABET = "abcdefghijklmnopqrstuvwxyz234567"
        private const val BITS_PER_CHARACTER = 5
        private const val BITS_PER_BYTE = 8
        private const val CHARACTER_MASK = 31

        /** The overlay of production: no layer at all. */
        @JvmField
        public val PRODUCTION: ReadModelOverlay = ReadModelOverlay(emptyList())

        /** The overlay of [rehearsal]: the rehearsal on top of production. */
        @JvmStatic
        public fun forRehearsal(rehearsal: RehearsalName): ReadModelOverlay =
            ReadModelOverlay(listOf(ReadModelOverlayLayer.forRehearsal(rehearsal)))

        /**
         * The overlay of a branch: the branch on top of its origin.
         *
         * A branch of a rehearsal sees the rehearsal live, so it has no fork point.
         *
         * @param branchId The identifier of the branch.
         * @param rehearsal The rehearsal the branch was started from, or `null` for a branch of production.
         * @param forkPoint The sequence number of production the branch was forked at, for a branch of production.
         */
        @JvmStatic
        @JvmOverloads
        public fun forBranch(branchId: String, rehearsal: RehearsalName?, forkPoint: Long? = null): ReadModelOverlay {
            val branch = branchSuffixFor(branchId)
            return if (rehearsal == null) {
                ReadModelOverlay(listOf(ReadModelOverlayLayer.forBranch(branch, null)), forkPoint)
            } else {
                ReadModelOverlay(listOf(ReadModelOverlayLayer.forBranch(branch, rehearsal), ReadModelOverlayLayer.forRehearsal(rehearsal)))
            }
        }

        /**
         * The suffix of a branch, derived from its identifier the way Chronicle derives it: ten characters of lowercase
         * base32 of the SHA-256 of the UTF-8 identifier.
         *
         * Chronicle's client does not expose the suffix, so this repeats Chronicle's `BranchSuffix.For(BranchId)`.
         */
        @JvmStatic
        public fun branchSuffixFor(branchId: String): String {
            val hash = MessageDigest.getInstance("SHA-256").digest(branchId.toByteArray(StandardCharsets.UTF_8))
            val result = StringBuilder(BRANCH_SUFFIX_LENGTH)
            var buffer = 0
            var bits = 0
            for (value in hash) {
                buffer = (buffer shl BITS_PER_BYTE) or (value.toInt() and 0xff)
                bits += BITS_PER_BYTE
                while (bits >= BITS_PER_CHARACTER && result.length < BRANCH_SUFFIX_LENGTH) {
                    result.append(BASE32_ALPHABET[(buffer shr (bits - BITS_PER_CHARACTER)) and CHARACTER_MASK])
                    bits -= BITS_PER_CHARACTER
                }
                if (result.length == BRANCH_SUFFIX_LENGTH) break
            }
            return result.toString()
        }
    }
}
