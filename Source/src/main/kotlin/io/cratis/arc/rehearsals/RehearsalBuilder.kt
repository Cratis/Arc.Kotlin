// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

import java.util.function.Consumer

/**
 * Builds a [RehearsalDefinition].
 *
 * ```java
 * RehearsalDefinition staging = RehearsalBuilder.rehearsal("Staging")
 *     .description("Against partners' test systems")
 *     .grants("Preview")
 *     .suspends("Payments/Settlement")
 *     .build();
 * ```
 */
public class RehearsalBuilder(private val name: RehearsalName) {
    private val grants = ArrayList<String>()
    private val suspends = ArrayList<String>()
    private var description = ""
    private var allowMerge = false

    /** Describes what the rehearsal is for. */
    public fun description(text: String): RehearsalBuilder = apply { description = text }

    /** Grants the [audiences] to every request that runs in the rehearsal. */
    public fun grants(vararg audiences: String): RehearsalBuilder = apply {
        audiences.map(String::trim).filter(String::isNotEmpty).forEach(grants::add)
    }

    /** Suspends the module, feature, slice or part [paths] (`/`-separated) for every request that runs in the rehearsal. */
    public fun suspends(vararg paths: String): RehearsalBuilder = apply {
        paths.map { it.trim().trim('/') }.filter(String::isNotEmpty).forEach(suspends::add)
    }

    /** Configures how the rehearsal relates to Chronicle. */
    public fun chronicle(configure: Consumer<RehearsalChronicleBuilder>): RehearsalBuilder = apply {
        val builder = RehearsalChronicleBuilder(allowMerge)
        configure.accept(builder)
        allowMerge = builder.allowsMerge
    }

    /** The rehearsal, with its grants and suspensions de-duplicated in the order they were given. */
    public fun build(): RehearsalDefinition = RehearsalDefinition(
        name,
        description,
        grants.distinct(),
        suspends.distinct(),
        if (allowMerge) RehearsalChronicleSettings(true) else RehearsalChronicleSettings.DEFAULT
    )

    public companion object {
        /** Starts declaring the rehearsal [name]; throws [InvalidRehearsalName] when the name is not valid. */
        @JvmStatic
        public fun rehearsal(name: String): RehearsalBuilder = RehearsalBuilder(RehearsalName(name))
    }
}
