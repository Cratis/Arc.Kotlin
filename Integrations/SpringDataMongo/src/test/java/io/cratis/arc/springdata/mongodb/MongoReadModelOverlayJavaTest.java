// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springdata.mongodb;

import io.cratis.arc.rehearsals.RehearsalName;
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlay;
import io.cratis.arc.springdata.mongodb.overlays.ChronicleMongoReadModelTombstones;
import io.cratis.arc.springdata.mongodb.overlays.MongoOverlayPipeline;
import io.cratis.arc.springdata.mongodb.overlays.MongoReadModelOverlays;
import java.util.List;
import org.bson.BsonString;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.MongoDatabaseFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

final class MongoReadModelOverlayJavaTest {
    @Test
    void factoriesAreWrappedAndPipelinesBuiltFromJava() {
        MongoDatabaseFactory factory = MongoReadModelOverlays.wrap(mock(MongoDatabaseFactory.class), new ChronicleMongoReadModelTombstones("Shop"));
        assertTrue(MongoReadModelOverlays.isWrapped(factory));
        assertSame(factory, MongoReadModelOverlays.wrap(factory));

        var stages = MongoOverlayPipeline.stages(
            "prices",
            ReadModelOverlay.forRehearsal(RehearsalName.of("Staging")),
            List.of(List.of(new BsonString("c"))));
        assertEquals("prices~staging", stages.get(2).getDocument("$unionWith").getString("coll").getValue());
    }
}
