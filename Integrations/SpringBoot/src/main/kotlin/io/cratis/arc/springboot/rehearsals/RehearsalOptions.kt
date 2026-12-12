// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot.rehearsals

import io.cratis.arc.rehearsals.RehearsalContext
import io.cratis.arc.rehearsals.RehearsalName
import io.cratis.arc.rehearsals.currentRehearsal
import java.util.concurrent.ConcurrentHashMap

/**
 * Options bound once for production and once for each rehearsal they are asked for, from the same section; a rehearsal
 * falls back to production for every key it does not set.
 */
public class RehearsalOptions<T : Any> internal constructor(
    private val configuration: RehearsalConfiguration,
    /** The section the options are bound from. */
    public val section: String,
    private val type: Class<T>
) {
    private val bound = ConcurrentHashMap<String, T>()

    /** The options of production. */
    public val production: T get() = forRehearsal(null)

    /** The options of [rehearsal]; production for `null`. */
    public fun forRehearsal(rehearsal: RehearsalName?): T =
        bound.computeIfAbsent(rehearsal?.physicalName.orEmpty()) { configuration.bind(section, type, rehearsal) }

    /** The options of the rehearsal of [context]. */
    public fun forContext(context: RehearsalContext): T = forRehearsal(context.name)

    /** The options of the rehearsal the current work runs in. */
    public suspend fun current(): T = forRehearsal(currentRehearsal())
}
