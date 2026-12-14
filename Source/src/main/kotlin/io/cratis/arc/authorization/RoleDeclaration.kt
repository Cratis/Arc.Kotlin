// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.authorization

/**
 * What Arc says about a role, as `GET /.cratis/authorization` has it.
 *
 * @property name The claim value the role is checked by.
 * @property description What the role is for; empty when unsaid.
 * @property carries The names of the roles a holder of this role also holds, in ordinal order.
 * @property operatorOnly Whether only the operator of the product may assign the role.
 */
public data class RoleDeclaration(
    val name: String,
    val description: String = "",
    val carries: List<String> = emptyList(),
    val operatorOnly: Boolean = false
)
