// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.conformance;

import io.cratis.arc.authorization.RoleDeclaration;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class RoleDeclarationJavaConformanceTest {
    @Test
    void roleDeclarationsCompiledBeforeSystemOwnerStillLinkWithDefaults() throws ReflectiveOperationException {
        var constructor = RoleDeclaration.class.getConstructor(
            String.class, String.class, List.class, boolean.class, int.class,
            Class.forName("kotlin.jvm.internal.DefaultConstructorMarker"));

        var role = constructor.newInstance("support", null, null, true, 0b1110, null);

        assertEquals(new RoleDeclaration("support", "", List.of(), false, false), role);
        assertEquals(new RoleDeclaration("support", "", List.of(), false), role);
    }
}
