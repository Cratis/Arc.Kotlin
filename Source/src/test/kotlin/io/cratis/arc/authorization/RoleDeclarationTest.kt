// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.authorization

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Code compiled before `systemOwner` existed calls `copy` with the old signature, directly from Java or through
 * `copy$default` from Kotlin. Both must still resolve and keep the role's `systemOwner`.
 */
internal class RoleDeclarationTest {
    private val role = RoleDeclaration("support", "Helps customers", listOf("reader"), operatorOnly = false, systemOwner = true)

    @Test
    fun `the copy with the old signature keeps systemOwner`() {
        val copy = RoleDeclaration::class.java
            .getMethod("copy", String::class.java, String::class.java, List::class.java, Boolean::class.javaPrimitiveType)
            .invoke(role, "support", "Supports customers", listOf("reader"), true)

        assertEquals(RoleDeclaration("support", "Supports customers", listOf("reader"), operatorOnly = true, systemOwner = true), copy)
    }

    @Test
    fun `the old copy with defaults keeps every unnamed property`() {
        // One bit per parameter, set where the caller left the default: every one but description.
        val defaultsButDescription = 0b1101
        val copy = RoleDeclaration::class.java
            .getMethod(
                "copy\$default",
                RoleDeclaration::class.java,
                String::class.java,
                String::class.java,
                List::class.java,
                Boolean::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Any::class.java
            )
            .invoke(null, role, null, "Supports customers", null, false, defaultsButDescription, null)

        assertEquals(role.copy(description = "Supports customers"), copy)
    }
}
