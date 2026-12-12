// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

import io.cratis.arc.rehearsals.RehearsalContext
import io.cratis.arc.rehearsals.RehearsalDefinition
import org.slf4j.LoggerFactory

/**
 * What a request layers on top of the gates and the grants the caller really holds: the preset of its rehearsal (the
 * declared audiences it grants and the parts it suspends), then the caller's own overrides as far as its permission allows.
 *
 * Suspensions are decided before any of this and are never overridable.
 */
public class AvailabilityLayers internal constructor(
    /** The rehearsal of the request, or `null` for production. */
    public val rehearsal: RehearsalDefinition?,
    /** The audiences the rehearsal preset grants that the application declares. */
    public val grants: Set<String>,
    /** The paths the rehearsal preset suspends. */
    public val presetSuspensions: List<String>,
    /** The overrides of the request, limited by its permission. */
    public val overrides: AvailabilityOverrides
) {
    /** Whether the request adds nothing on top of production. */
    @get:JvmName("isEmpty")
    public val isEmpty: Boolean get() = rehearsal == null && overrides.isEmpty

    /** The audiences [held] by the caller, with the preset grants and the overrides applied. */
    public fun applyTo(held: Collection<String>): Set<String> {
        if (grants.isEmpty() && overrides.enabledAudiences.isEmpty() && overrides.disabledAudiences.isEmpty()) return held.toSet()
        return (held.toSet() + grants + overrides.enabledAudiences) - overrides.disabledAudiences.toSet()
    }

    /** Whether the rehearsal preset suspends [part]. */
    public fun suspendsByPreset(part: AvailabilityPart): Boolean = presetSuspensions.any { suspended ->
        covers(suspended, part.path, part.name) ||
            (part.owner != null && covers(suspended, part.ownerPath!!, part.owner)) ||
            isWithin(segmentsOf(part), suspended)
    }

    /** What the caller switched for [part]: off wins over on, and a path covers everything beneath it. */
    public fun switchOf(part: AvailabilityPart): AvailabilitySwitch {
        if (overrides.enabledPaths.isEmpty() && overrides.disabledPaths.isEmpty()) return AvailabilitySwitch.None
        val segments = segmentsOf(part)
        return when {
            overrides.disabledPaths.any { isWithin(segments, it) } -> AvailabilitySwitch.Off
            overrides.enabledPaths.any { isWithin(segments, it) } -> AvailabilitySwitch.On
            else -> AvailabilitySwitch.None
        }
    }

    public companion object {
        private val logger = LoggerFactory.getLogger(AvailabilityLayers::class.java)

        /** Nothing on top of production. */
        @JvmField
        public val NONE: AvailabilityLayers = AvailabilityLayers(null, emptySet(), emptyList(), AvailabilityOverrides.NONE)

        /**
         * The layers of [context]: the preset grants limited to the [declaredAudiences], and the overrides decoded against
         * [manifest] and limited by the permission. Overrides that cannot be decoded are dropped and logged.
         */
        @JvmStatic
        public fun of(context: RehearsalContext, manifest: AvailabilityOverrideManifest, declaredAudiences: Set<String>): AvailabilityLayers {
            if (context.rehearsal == null && context.availabilityOverrides == null) return NONE
            val rehearsal = context.rehearsal
            val grants = rehearsal?.grants.orEmpty().filter(declaredAudiences::contains).toSet()
            val overrides = context.availabilityOverrides?.let { text ->
                val decoding = AvailabilityOverrideEncoding.decode(text, manifest)
                decoding.overrides?.permittedBy(context.overridePermission) ?: run {
                    logger.info("The availability overrides of a request could not be applied and were dropped: {}", decoding.failure)
                    AvailabilityOverrides.NONE
                }
            } ?: AvailabilityOverrides.NONE
            return AvailabilityLayers(rehearsal, grants, rehearsal?.suspends.orEmpty(), overrides)
        }

        /** The module, feature and slice segments of [part]: a feature with sub-features is one segment for each name. */
        @JvmStatic
        public fun segmentsOf(part: AvailabilityPart): List<String> =
            listOf(part.module, part.feature, part.slice).flatMap { it.split('.') }.filter(String::isNotEmpty)

        /** Every path from the module down to the slice of [part]: `Fleet`, `Fleet/Billing`, ... */
        @JvmStatic
        public fun pathsOf(part: AvailabilityPart): List<String> {
            val segments = segmentsOf(part)
            return (1..segments.size).map { segments.take(it).joinToString("/") }
        }

        private fun isWithin(segments: List<String>, ancestor: String): Boolean {
            val path = ancestor.split('/').filter(String::isNotEmpty)
            return path.isNotEmpty() && path.size <= segments.size && path == segments.take(path.size)
        }
    }
}
