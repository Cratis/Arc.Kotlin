// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot;

import java.util.List;
import java.util.regex.Pattern;

final class ConfiguredRoleNames {
    // Match blank entries and the Servlet reserved names, including whitespace trimmed during role resolution.
    private static final Pattern INVALID_NAME =
        Pattern.compile("[\\p{javaWhitespace}\\p{javaSpaceChar}]*+\\*{0,2}[\\p{javaWhitespace}\\p{javaSpaceChar}]*");

    private ConfiguredRoleNames() {}

    static void validate(String setting, List<String> names) {
        if (names.isEmpty()) {
            throw invalidName(setting, "");
        }
        for (String name : names) {
            if (name == null || INVALID_NAME.matcher(name).matches()) {
                throw invalidName(setting, name);
            }
        }
    }

    private static IllegalArgumentException invalidName(String setting, String name) {
        return new IllegalArgumentException(setting + ": '" + name
            + "' is not a valid role name; use a nonblank name other than '*' or '**'.");
    }
}
