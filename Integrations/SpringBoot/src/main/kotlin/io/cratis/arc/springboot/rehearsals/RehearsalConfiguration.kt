// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot.rehearsals

import io.cratis.arc.rehearsals.RehearsalName
import io.cratis.arc.rehearsals.Rehearsals
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Function
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver
import org.springframework.boot.context.properties.source.ConfigurationProperty
import org.springframework.boot.context.properties.source.ConfigurationPropertyName
import org.springframework.boot.context.properties.source.ConfigurationPropertySource
import org.springframework.boot.context.properties.source.ConfigurationPropertySources
import org.springframework.boot.context.properties.source.ConfigurationPropertyState
import org.springframework.core.env.Environment

/**
 * The configuration of production and of every rehearsal.
 *
 * The production key is unchanged; a rehearsal's value lives at `rehearsals.<Name>.<key>` and every key a rehearsal does
 * not set falls back to production:
 *
 * ```yaml
 * partner-api:
 *   base-url: https://api.partner.com
 *   timeout: 30s
 * rehearsals:
 *   Staging:
 *     partner-api:
 *       base-url: https://sandbox.partner.com
 * ```
 */
public class RehearsalConfiguration(environment: Environment, private val rehearsals: Rehearsals) {
    private val sources: Iterable<ConfigurationPropertySource> = ConfigurationPropertySources.get(environment)
    private val placeholders = PropertySourcesPlaceholdersResolver(environment)
    private val production = Binder(sources, placeholders)
    private val binders = ConcurrentHashMap<String, Binder>()
    private val registered = CopyOnWriteArrayList<RehearsalIntegration>()

    /** The integrations registered through [options] and [instances], in registration order. */
    public val integrations: List<RehearsalIntegration> get() = registered.distinct()

    /** The binder that reads the configuration as [rehearsal] sees it; production for `null`. */
    public fun binder(rehearsal: RehearsalName?): Binder = if (rehearsal == null) production else binders.computeIfAbsent(rehearsal.physicalName) {
        val prefix = ConfigurationPropertyName.of("$SECTION.${rehearsal.physicalName}")
        Binder(listOf(RehearsalOverlaySource(sources, prefix)) + sources, placeholders)
    }

    /** The [section] as [rehearsal] sees it; production for `null`. */
    public fun section(section: String, rehearsal: RehearsalName?): RehearsalSection = RehearsalSection(rehearsal, binder(rehearsal), section)

    /** Binds [section] to [type] as [rehearsal] sees it; production for `null`. */
    public fun <T : Any> bind(section: String, type: Class<T>, rehearsal: RehearsalName?): T = binder(rehearsal).bindOrCreate(section, type)

    /** Whether [rehearsal] sets anything of its own under [section], or uses production's configuration there. */
    public fun hasOwnSection(rehearsal: RehearsalName, section: String): Boolean {
        val name = ConfigurationPropertyName.of("$SECTION.${rehearsal.physicalName}").append(ConfigurationPropertyName.adapt(section, '.'))
        return sources.any { it.getConfigurationProperty(name) != null || it.containsDescendantOf(name) == ConfigurationPropertyState.PRESENT }
    }

    /** Binds [type] from [section] for production and every rehearsal, and reports at startup the rehearsals that use production's. */
    public fun <T : Any> options(section: String, type: Class<T>): RehearsalOptions<T> {
        registered += RehearsalIntegration(type.simpleName, section)
        return RehearsalOptions(this, section, type)
    }

    /**
     * Creates one [T] for production and one for each rehearsal from [section] as that rehearsal sees it, such as a client
     * with a base address or credentials. Instances that are [AutoCloseable] are closed with the application.
     */
    public fun <T : Any> instances(name: String, section: String, factory: Function<RehearsalSection, T>): RehearsalInstances<T> {
        registered += RehearsalIntegration(name, section)
        return RehearsalInstances(this, section, factory)
    }

    /** The registered integrations that have no section of their own in a declared rehearsal, by rehearsal. */
    public fun fallingBackToProduction(): List<Pair<RehearsalName, RehearsalIntegration>> =
        rehearsals.all.flatMap { rehearsal ->
            integrations.filterNot { hasOwnSection(rehearsal.name, it.section) }.map { rehearsal.name to it }
        }

    public companion object {
        /** The section that holds the configuration of the rehearsals. */
        public const val SECTION: String = "rehearsals"

        /** The key of [key] in [rehearsal]: `rehearsals.<Name>.<key>`. */
        @JvmStatic
        public fun keyFor(rehearsal: RehearsalName, key: String): String = "$SECTION.${rehearsal.value()}.$key"
    }
}

// Reads `rehearsals.<name>.<key>` as `<key>`, so the rehearsal's value shadows production's and production fills the rest.
private class RehearsalOverlaySource(
    private val sources: Iterable<ConfigurationPropertySource>,
    private val prefix: ConfigurationPropertyName
) : ConfigurationPropertySource {
    override fun getConfigurationProperty(name: ConfigurationPropertyName): ConfigurationProperty? {
        if (name.isEmpty) return null
        val prefixed = prefix.append(name)
        return sources.firstNotNullOfOrNull { it.getConfigurationProperty(prefixed) }?.let { found ->
            ConfigurationProperty(name, found.value, found.origin)
        }
    }

    override fun containsDescendantOf(name: ConfigurationPropertyName): ConfigurationPropertyState {
        val states = sources.map { it.containsDescendantOf(prefix.append(name)) }
        return when {
            states.any { it == ConfigurationPropertyState.PRESENT } -> ConfigurationPropertyState.PRESENT
            states.any { it == ConfigurationPropertyState.UNKNOWN } -> ConfigurationPropertyState.UNKNOWN
            else -> ConfigurationPropertyState.ABSENT
        }
    }
}
