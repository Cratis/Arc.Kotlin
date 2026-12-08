// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot;

/** An HTTP header a development tool such as Lens sends with the selected user and tenant. */
public final class ArcDevelopmentHeader {
    private String name = "";
    private String value = "";
    private String description = "";

    /** Gets the header name. */
    public String getName() {
        return name;
    }

    /** Sets the header name. */
    public void setName(String value) {
        name = value == null ? "" : value;
    }

    /** Gets the default value, which may use variables such as {@code {user.id}}. */
    public String getValue() {
        return value;
    }

    /** Sets the default value. */
    public void setValue(String value) {
        this.value = value == null ? "" : value;
    }

    /** Gets what the header is for, shown to the developer. */
    public String getDescription() {
        return description;
    }

    /** Sets what the header is for. */
    public void setDescription(String value) {
        description = value == null ? "" : value;
    }
}
