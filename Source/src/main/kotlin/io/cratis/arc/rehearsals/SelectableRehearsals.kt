// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

/** What `GET /.cratis/rehearsals/selectable` answers: the selectable rehearsals and the override permission (`none`, `narrow`, `widen`). */
public data class SelectableRehearsals(
    public val rehearsals: List<String>,
    public val overridePermission: String
)
