// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.authorization

import kotlin.reflect.KClass

/**
 * A role declared as a type. Extend it, state what the role is for and register the class as a bean, and the role is
 * served by `GET /.cratis/authorization`. Use the class where a role name is expected: `@Roles(types = [Maintainer::class])`.
 *
 * The name of the role is the simple name of the class unless [RoleName] says otherwise.
 *
 * @property description What the role is for; empty when unsaid.
 * @property carries The roles a holder of this role also holds.
 * @property operatorOnly Whether only the operator of the product may assign the role.
 */
public abstract class Role @JvmOverloads constructor(
    public val description: String = "",
    carries: List<KClass<out Role>> = emptyList(),
    public val operatorOnly: Boolean = false
) {
    /** The roles a holder of this role also holds. */
    public val carries: List<KClass<out Role>> = java.util.List.copyOf(carries)

    /** The claim value the role is checked by. */
    public val name: String get() = roleNameOf(this::class)

    /** What Arc says about the role. */
    public fun declaration(): RoleDeclaration =
        RoleDeclaration(
            name,
            description,
            carries.map(::roleNameOf).distinct().sorted(),
            operatorOnly,
            this::class.java.isAnnotationPresent(SystemOwnerRole::class.java)
        )
}

/** The claim value of a role class: its [RoleName], or its simple name. */
public fun roleNameOf(role: KClass<out Role>): String =
    role.java.getAnnotation(RoleName::class.java)?.value?.takeIf(String::isNotBlank)
        ?: role.java.simpleName
