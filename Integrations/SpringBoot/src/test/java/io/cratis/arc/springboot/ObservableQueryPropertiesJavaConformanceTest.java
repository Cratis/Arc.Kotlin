// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ObservableQueryPropertiesJavaConformanceTest {
    @Test
    void singleRequestSubscribeIsOptInFromJava() {
        var observable = new ArcProperties().getObservableQueries();
        assertFalse(observable.isSingleRequestSubscribe());

        observable.setSingleRequestSubscribe(true);
        assertTrue(observable.isSingleRequestSubscribe());
    }
}
