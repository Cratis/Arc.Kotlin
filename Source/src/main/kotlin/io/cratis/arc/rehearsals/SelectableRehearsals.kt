// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

/**
 * What `GET /.cratis/rehearsals/selectable` answers: the selectable rehearsals, the override permission (`none`, `narrow`,
 * `widen`) inside the rehearsal asked for, and why that rehearsal is refused, when it is.
 */
public data class SelectableRehearsals @JvmOverloads constructor(
    public val rehearsals: List<String>,
    public val overridePermission: String,
    /** Why the rehearsal asked for is refused, in its wire form (such as `not-available` or `forbidden`), or `null`. */
    public val refusal: String? = null
)
