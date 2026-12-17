// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.authorization

import kotlin.jvm.internal.DefaultConstructorMarker

/**
 * What Arc says about a role, as `GET /.cratis/authorization` has it.
 *
 * @property name The claim value the role is checked by.
 * @property description What the role is for; empty when unsaid.
 * @property carries The names of the roles a holder of this role also holds, in ordinal order.
 * @property operatorOnly Whether only the operator of the product may assign the role.
 * @property systemOwner Whether the role is for the organization that owns the solution: it is surfaced and assignable only
 * in the system owner tenant.
 */
public data class RoleDeclaration @JvmOverloads constructor(
    val name: String,
    val description: String = "",
    val carries: List<String> = emptyList(),
    val operatorOnly: Boolean = false,
    val systemOwner: Boolean = false
) {
    /**
     * The Kotlin default-argument constructor from before [systemOwner]. The mask uses the old parameter positions.
     */
    @Deprecated("Kept for binary compatibility; use the constructor that takes systemOwner.", level = DeprecationLevel.HIDDEN)
    public constructor(
        name: String,
        description: String?,
        carries: List<String>?,
        operatorOnly: Boolean,
        mask: Int,
        @Suppress("UNUSED_PARAMETER") marker: DefaultConstructorMarker?,
    ) : this(
        name,
        if (mask and 0b0010 != 0) "" else description!!,
        if (mask and 0b0100 != 0) emptyList() else carries!!,
        mask and 0b1000 == 0 && operatorOnly,
        systemOwner = false,
    )

    /**
     * The `copy` from before [systemOwner], kept so code compiled against it still runs. It keeps [systemOwner].
     */
    @Deprecated("Kept for binary compatibility; use the copy that takes systemOwner.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        name: String = this.name,
        description: String = this.description,
        carries: List<String> = this.carries,
        operatorOnly: Boolean = this.operatorOnly
    ): RoleDeclaration = RoleDeclaration(name, description, carries, operatorOnly, systemOwner)
}
