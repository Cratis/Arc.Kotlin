// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.switching

import java.lang.Boolean.TYPE as BOOLEAN
import java.lang.Integer.TYPE as INT
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/** Callers compiled against 7.16 (five settings) and 7.17 to 7.24 (two switches) keep linking. */
internal class SwitchingOptionsBinaryCompatibilityTest {
    private val marker: Class<*> = Class.forName("kotlin.jvm.internal.DefaultConstructorMarker")

    @ParameterizedTest
    @CsvSource(
        "true,true,0,true,true",
        "true,true,1,false,true",
        "true,true,2,true,false",
        "true,true,3,false,false",
        "false,true,0,false,true"
    )
    fun `the default-argument constructor and copy of the two switches link and honour the omitted mask`(
        tenant: Boolean,
        rehearsal: Boolean,
        omitted: Int,
        expectedTenant: Boolean,
        expectedRehearsal: Boolean
    ) {
        val created = SwitchingOptions::class.java
            .getDeclaredConstructor(BOOLEAN, BOOLEAN, INT, marker)
            .newInstance(tenant, rehearsal, omitted, null)
        assertEquals(SwitchingOptions(expectedTenant, expectedRehearsal), created)

        val source = SwitchingOptions(allowTenantSwitching = true, allowRehearsalSwitching = true, rehearsalRoles = listOf("Tester"))
        val copied = SwitchingOptions::class.java
            .getMethod("copy\$default", SwitchingOptions::class.java, BOOLEAN, BOOLEAN, INT, Any::class.java)
            .invoke(null, source, false, false, omitted, null) as SwitchingOptions
        assertEquals(omitted and 1 != 0, copied.allowTenantSwitching)
        assertEquals(omitted and 2 != 0, copied.allowRehearsalSwitching)
        @Suppress("DEPRECATION")
        assertEquals(listOf("Tester"), copied.rehearsalRoles)
    }

    @ParameterizedTest
    @CsvSource("2", "3", "4", "5")
    fun `the constructors of 7_16 link`(parameters: Int) {
        val types = listOf(BOOLEAN, BOOLEAN, List::class.java, AvailabilityOverridePermission::class.java, List::class.java)
        SwitchingOptions::class.java.getConstructor(*types.take(parameters).toTypedArray())
        SwitchingOptions::class.java.getDeclaredConstructor(*(types + INT + marker).toTypedArray())
    }
}
