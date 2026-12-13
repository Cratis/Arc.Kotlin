// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

import io.cratis.arc.availability.AvailabilityExpression
import io.cratis.arc.switching.AvailabilityOverridePermission
import java.util.function.Consumer

/**
 * Builds a [RehearsalDefinition].
 *
 * ```java
 * RehearsalDefinition staging = RehearsalBuilder.rehearsal("Staging")
 *     .description("Against partners' test systems")
 *     .grants("Preview")
 *     .suspends("Payments/Settlement")
 *     .availableFor("Rehearsers")
 *     .authorize("RehearsalUsers")
 *     .allowsOverrides(AvailabilityOverridePermission.Narrow, overrides -> overrides.availableFor("Testers"))
 *     .build();
 * ```
 */
public class RehearsalBuilder(private val name: RehearsalName) {
    private val grants = ArrayList<String>()
    private val suspends = ArrayList<String>()
    private var description = ""
    private var allowMerge = false
    private val access = RehearsalGatesBuilder()
    private var overrides = RehearsalOverrides.NONE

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

    /**
     * Makes the rehearsal selectable by callers holding any of the [audiences]. Audiences are evaluated as in production:
     * tenant, user and system grants only, never the rehearsal's own preset or rehearsal-level grants.
     */
    public fun availableFor(vararg audiences: String): RehearsalBuilder = apply { access.availableFor(audiences) }

    /** Makes the rehearsal selectable by callers for whom the availability [expression] holds, as in production. */
    public fun available(expression: AvailabilityExpression): RehearsalBuilder = apply { access.available(expression) }

    /** Requires callers to satisfy the authorization [policy] (an Arc authorization policy name) to select the rehearsal. */
    public fun authorize(policy: String): RehearsalBuilder = apply { access.authorize(policy) }

    /**
     * Lets callers who pass the gates [configure] declares override availability inside the rehearsal, as far as [permission]
     * allows. Gates that declare nothing let nobody override outside Development. Suspensions are never overridable.
     */
    public fun allowsOverrides(permission: AvailabilityOverridePermission, configure: Consumer<RehearsalOverridesBuilder>): RehearsalBuilder = apply {
        val builder = RehearsalOverridesBuilder()
        configure.accept(builder)
        overrides = if (permission == AvailabilityOverridePermission.None) RehearsalOverrides.NONE else RehearsalOverrides(permission, builder.build())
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
        if (allowMerge) RehearsalChronicleSettings(true) else RehearsalChronicleSettings.DEFAULT,
        access.build(),
        overrides
    )

    public companion object {
        /** Starts declaring the rehearsal [name]; throws [InvalidRehearsalName] when the name is not valid. */
        @JvmStatic
        public fun rehearsal(name: String): RehearsalBuilder = RehearsalBuilder(RehearsalName(name))
    }
}
