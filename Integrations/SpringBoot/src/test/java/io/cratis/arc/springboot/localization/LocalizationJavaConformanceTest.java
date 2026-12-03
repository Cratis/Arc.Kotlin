// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot.localization;

import io.cratis.arc.json.ArcObjectMapper;
import io.cratis.arc.localization.UiLanguage;
import io.cratis.arc.results.ValidationResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LocalizationJavaConformanceTest {
    @Test
    void rendersForEachRecipientWithoutARequestAndFreezesCatalogs() {
        var builder = new ArcLocalization.Builder(List.of("en", "fr", "fr-CA"), "en")
            .addCatalog("en", Map.of("title", "Welcome", "fallback", "Details"))
            .addCatalog("fr", Map.of("title", "Bienvenue"));
        assertThrows(IllegalArgumentException.class, () ->
            builder.addCatalog("FR", Map.of("title", "duplicate", "other", "Should not register")));
        var localization = builder.build();
        assertEquals("Bienvenue", localization.message(UiLanguage.withLanguage("fr-CA"), "title"));
        assertEquals("Welcome", localization.message(UiLanguage.withLanguage("en"), "title"));
        assertEquals("Details", localization.message("fr-CA", "fallback"));
        assertNull(localization.message("fr", "other"));
        assertThrows(IllegalStateException.class, () -> builder.addCatalog("en", Map.of("other", "Late")));
    }

    @Test
    void acceptsOnlyPortableMessageArguments() {
        var finding = ValidationResult.error("English fallback", List.of(), null, "rule", "Range").withMessageArguments(Map.of(
            "field", "count", "strict", true, "min", 0, "ratio", 0.5,
            "unsafe", 9_007_199_254_740_992L, "nan", Double.NaN, "object", List.of("do not serialize")
        ));
        var mapper = ArcObjectMapper.create();
        var reread = mapper.readValue(mapper.writeValueAsString(finding), ValidationResult.class);
        assertEquals(Map.of("field", "count", "strict", true, "min", 0, "ratio", 0.5), reread.getMessageArguments());
    }
}
