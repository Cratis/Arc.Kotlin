// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

@file:JvmName("RehearsalDeclarations")

package io.cratis.arc.rehearsals

/**
 * Declares the rehearsal [name] in Kotlin:
 *
 * ```kotlin
 * @Bean
 * fun staging() = rehearsal("Staging") {
 *     description("Against partners' test systems")
 *     grants("Preview")
 *     suspends("Payments/Settlement")
 *     availableFor("Rehearsers")
 *     authorize("RehearsalUsers")
 *     allowsOverrides(AvailabilityOverridePermission.Narrow) { it.availableFor("Testers") }
 * }
 * ```
 */
public fun rehearsal(name: String, configure: RehearsalBuilder.() -> Unit = {}): RehearsalDefinition =
    RehearsalBuilder.rehearsal(name).apply(configure).build()
