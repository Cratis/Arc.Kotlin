// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot;

import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;

final class ConfiguredRoleNames {
    // Match the whitespace trimmed during role resolution.
    private static final String WHITESPACE = "[\\p{javaWhitespace}\\p{javaSpaceChar}]";
    private static final Pattern BLANK_NAME = Pattern.compile(WHITESPACE + "*");
    private static final Pattern RESERVED_NAME = Pattern.compile(WHITESPACE + "*+\\*{1,2}" + WHITESPACE + "*");

    private ConfiguredRoleNames() {}

    static void validateNonblank(String setting, List<String> names) {
        if (names.isEmpty()) {
            throw invalidName(setting, "");
        }
        validate(setting, names, name -> isBlank(name) || isReserved(name));
    }

    static void rejectReserved(String setting, List<String> names) {
        validate(setting, names, ConfiguredRoleNames::isReserved);
    }

    private static void validate(String setting, List<String> names, Predicate<String> invalid) {
        for (String name : names) {
            if (invalid.test(name)) {
                throw invalidName(setting, name);
            }
        }
    }

    static boolean isReserved(String name) {
        return name != null && RESERVED_NAME.matcher(name).matches();
    }

    private static boolean isBlank(String name) {
        return name == null || BLANK_NAME.matcher(name).matches();
    }

    private static IllegalArgumentException invalidName(String setting, String name) {
        return new IllegalArgumentException(setting + ": '" + name
            + "' is not a valid role name; use a nonblank name other than '*' or '**'.");
    }
}
