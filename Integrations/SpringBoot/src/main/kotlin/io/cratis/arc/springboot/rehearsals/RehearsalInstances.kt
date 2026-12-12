// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot.rehearsals

import io.cratis.arc.rehearsals.RehearsalContext
import io.cratis.arc.rehearsals.RehearsalName
import io.cratis.arc.rehearsals.currentRehearsal
import java.util.concurrent.ConcurrentHashMap
import java.util.function.Function
import org.slf4j.LoggerFactory

/**
 * One instance for production and one for each rehearsal, each created once from the configuration section as that
 * rehearsal sees it. Instances that are [AutoCloseable] are closed when this is closed, which Spring does with the
 * application.
 */
public class RehearsalInstances<T : Any> internal constructor(
    private val configuration: RehearsalConfiguration,
    /** The section the instances are created from. */
    public val section: String,
    private val factory: Function<RehearsalSection, T>
) : AutoCloseable {
    private val instances = ConcurrentHashMap<String, T>()

    /** The instance of production. */
    public val production: T get() = forRehearsal(null)

    /** The instance of [rehearsal]; production for `null`. */
    public fun forRehearsal(rehearsal: RehearsalName?): T =
        instances.computeIfAbsent(rehearsal?.physicalName.orEmpty()) { factory.apply(configuration.section(section, rehearsal)) }

    /** The instance of the rehearsal of [context]. */
    public fun forContext(context: RehearsalContext): T = forRehearsal(context.name)

    /** The instance of the rehearsal the current work runs in. */
    public suspend fun current(): T = forRehearsal(currentRehearsal())

    override fun close() {
        val created = instances.values.toList()
        instances.clear()
        created.filterIsInstance<AutoCloseable>().forEach { instance ->
            try {
                instance.close()
            } catch (error: Exception) {
                logger.warn("An instance of the section '{}' could not be closed", section, error)
            }
        }
    }

    private companion object {
        val logger = LoggerFactory.getLogger(RehearsalInstances::class.java)
    }
}
