// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot;

import java.util.Arrays;

/** Exposure settings for the command and query catalogs and the authorization manifest. */
public final class ArcIntrospectionProperties {
    private boolean enabled = true;
    private String roles;

    /** Gets whether the catalogs and manifest are mapped. Defaults to true. */
    public boolean isEnabled() {
        return enabled;
    }

    /** Sets whether the catalogs and manifest are mapped. */
    public void setEnabled(boolean value) {
        enabled = value;
    }

    /** Gets the comma-separated discovery roles, or null to retain the default access to each endpoint. */
    public String getRoles() {
        return roles;
    }

    /** Requires callers to be authenticated and have at least one of these comma-separated discovery roles. */
    public void setRoles(String value) {
        if (value == null) {
            roles = null;
            return;
        }
        var names = Arrays.stream(value.split(",", -1)).map(String::strip).toList();
        if (names.contains("")) {
            throw new IllegalArgumentException("Introspection roles must be a comma-separated list of nonempty roles.");
        }
        roles = String.join(",", names);
    }
}
