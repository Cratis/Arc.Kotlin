// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ArcIntrospectionPropertiesJavaConformanceTest {
    @Test
    void configuresDiscoveryFromJava() {
        var properties = new ArcProperties();
        assertTrue(properties.getIntrospection().isEnabled());
        assertNull(properties.getIntrospection().getRoles());

        var introspection = new ArcIntrospectionProperties();
        introspection.setEnabled(false);
        introspection.setRoles("Auditor, DiscoveryReader");
        properties.setIntrospection(introspection);

        assertFalse(properties.getIntrospection().isEnabled());
        assertEquals("Auditor,DiscoveryReader", properties.getIntrospection().getRoles());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", ",Auditor", "Auditor,", "Auditor, ,DiscoveryReader"})
    void refusesAnEmptyDiscoveryRole(String roles) {
        var introspection = new ArcProperties().getIntrospection();

        assertThrows(IllegalArgumentException.class, () -> introspection.setRoles(roles));
    }
}
