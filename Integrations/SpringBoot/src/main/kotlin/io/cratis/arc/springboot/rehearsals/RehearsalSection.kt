// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot.rehearsals

import io.cratis.arc.rehearsals.RehearsalName
import org.springframework.boot.context.properties.bind.Binder

/** A configuration section as one rehearsal sees it: its own values, falling back to production's. */
public class RehearsalSection internal constructor(
    /** The rehearsal, or `null` for production. */
    public val rehearsal: RehearsalName?,
    private val binder: Binder,
    /** The path of the section, such as `partner-api`. */
    public val path: String
) {
    /** The value of [key] below the section, such as `base-url`, or `null` when neither the rehearsal nor production sets it. */
    public fun value(key: String): String? = binder.bind("$path.$key", String::class.java).orElse(null)

    /** The section bound to [type]. */
    public fun <T : Any> bind(type: Class<T>): T = binder.bindOrCreate(path, type)
}
