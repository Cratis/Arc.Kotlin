// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals.readmodels

import io.cratis.arc.rehearsals.RehearsalName

/**
 * One layer of a [ReadModelOverlay]: a rehearsal, a branch of production or a branch of a rehearsal.
 *
 * The read models of every layer are in the namespace's read model database, named `{name}~{suffix}`.
 *
 * What a layer removed is kept with its event store data, the way Chronicle lays it out. A rehearsal has an event store
 * database of its own, `{event store}+es+{namespace}~{rehearsal}`, with nothing suffixed in it. A branch keeps suffixed
 * collections and tables, `{name}~{branch}`, in the event store database of its origin: production's for a branch of
 * production, the rehearsal's for a branch of a rehearsal.
 *
 * @param rehearsal The physical (lowercased) name of the rehearsal the layer belongs to; `null` for a branch of production.
 * @param branch The suffix of the branch, ten characters of lowercase base32; `null` for the rehearsal itself.
 * @throws ReadModelOverlayLayerIsEmpty Neither a rehearsal nor a branch is given.
 */
public class ReadModelOverlayLayer(rehearsal: String?, branch: String?) {
    /** The physical (lowercased) name of the rehearsal the layer belongs to, or `null` for a branch of production. */
    public val rehearsal: String? = rehearsal?.takeIf(String::isNotEmpty)

    /** The suffix of the branch, or `null` for the rehearsal itself. */
    public val branch: String? = branch?.takeIf(String::isNotEmpty)

    /** The suffix the read models of the layer are named with: the rehearsal, the branch, or `{rehearsal}~{branch}`. */
    public val suffix: String

    init {
        if (this.rehearsal == null && this.branch == null) throw ReadModelOverlayLayerIsEmpty()
        suffix = when {
            this.rehearsal == null -> this.branch!!
            this.branch == null -> this.rehearsal
            else -> "${this.rehearsal}${ReadModelOverlay.SEPARATOR}${this.branch}"
        }
    }

    /**
     * The namespace whose event store database holds the event store data of the layer.
     *
     * @param namespace The namespace production works in.
     * @return `{namespace}~{rehearsal}` for a rehearsal and a branch of it; the namespace itself for a branch of production.
     */
    public fun eventStoreNamespace(namespace: String): String =
        if (rehearsal == null) namespace else "$namespace${ReadModelOverlay.SEPARATOR}$rehearsal"

    /**
     * The name a collection or table of the event store has for the layer, within the database of [eventStoreNamespace].
     *
     * @param name The name the collection or table has in production.
     * @return The name followed by `~{branch}` for a branch; the name itself for a rehearsal.
     */
    public fun eventStoreName(name: String): String =
        if (branch == null) name else "$name${ReadModelOverlay.SEPARATOR}$branch"

    override fun equals(other: Any?): Boolean =
        other is ReadModelOverlayLayer && rehearsal == other.rehearsal && branch == other.branch

    override fun hashCode(): Int = 31 * (rehearsal?.hashCode() ?: 0) + (branch?.hashCode() ?: 0)

    override fun toString(): String = suffix

    public companion object {
        /** The layer of [rehearsal]. */
        @JvmStatic
        public fun forRehearsal(rehearsal: RehearsalName): ReadModelOverlayLayer = ReadModelOverlayLayer(rehearsal.physicalName, null)

        /** The layer of the branch with [branch] as suffix, started from [rehearsal], or from production when `null`. */
        @JvmStatic
        public fun forBranch(branch: String, rehearsal: RehearsalName?): ReadModelOverlayLayer =
            ReadModelOverlayLayer(rehearsal?.physicalName, branch)
    }
}
