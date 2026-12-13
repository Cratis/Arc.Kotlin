// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

import io.cratis.arc.authorization.ArcPrincipal
import java.util.Locale

/** What a [RehearsalResolver] reads from a request, captured once at request entry. */
public class RehearsalRequest @JvmOverloads constructor(
    /** The authenticated caller. */
    public val principal: ArcPrincipal,
    /** The request headers by name; names are matched without regard to case, and every value of a header counts. */
    headers: Map<String, List<String>>,
    /** What AuthProxy wrote, when the host proved the request came through AuthProxy; `null` otherwise. */
    public val proof: ForwardedRehearsalProof? = null,
    /** The tenant of the request, or `null` when it is not known; the audiences of a rehearsal's gates are decided in it. */
    public val tenantId: String? = null
) {
    private val headers: Map<String, List<String>> = headers.entries
        .groupBy({ it.key.lowercase(Locale.ROOT) }, { it.value })
        .mapValues { (_, values) -> values.flatten() }

    /** Every value of the header [name]. */
    public fun headerValues(name: String): List<String> = headers[name.lowercase(Locale.ROOT)].orEmpty()
}
