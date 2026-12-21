// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot;

import io.cratis.arc.queries.QueryPerformerRegistry;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class QueryRegistryJavaConformanceTest {
    @Test
    void originalQueryRegistryFactoryDescriptorRemainsCallable() throws Throwable {
        var factory = MethodHandles.publicLookup().findVirtual(
            ArcAutoConfiguration.class, "arcQueryPerformerRegistry", MethodType.methodType(QueryPerformerRegistry.class));

        var registry = (QueryPerformerRegistry) factory.invokeExact(new ArcAutoConfiguration());

        assertTrue(registry.snapshot().isEmpty());
    }

    @Test
    void springCreatesOneQueryPerformerRegistry() {
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ArcAutoConfiguration.class))
            .run(context -> assertEquals(1, context.getBeansOfType(QueryPerformerRegistry.class).size()));
    }
}
