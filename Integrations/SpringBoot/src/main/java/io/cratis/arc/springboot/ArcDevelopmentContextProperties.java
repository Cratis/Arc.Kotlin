// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot;

import java.util.ArrayList;
import java.util.List;

/**
 * What {@code GET /.cratis/context} tells a development tool such as Lens, besides the tenant header, which follows the
 * tenancy properties.
 */
public final class ArcDevelopmentContextProperties {
    private boolean replaceIdentityHeaders;
    private List<ArcDevelopmentHeader> headers = new ArrayList<>();

    /** Gets whether {@link #getHeaders()} carry the identity, so the tool leaves out the Microsoft headers. */
    public boolean isReplaceIdentityHeaders() {
        return replaceIdentityHeaders;
    }

    /** Sets whether the headers carry the identity. Set it when your authentication reads other headers. */
    public void setReplaceIdentityHeaders(boolean value) {
        replaceIdentityHeaders = value;
    }

    /**
     * Gets the headers the tool sends with the selected user and tenant. A value may use variables the tool fills from
     * the selected user and tenant, such as {@code {user.id}}, {@code {user.roles}}, {@code {user.claims.org_id}} and
     * {@code {tenant.id}}; a header it cannot fill is left out.
     */
    public List<ArcDevelopmentHeader> getHeaders() {
        return headers;
    }

    /** Sets the headers the tool sends. */
    public void setHeaders(List<ArcDevelopmentHeader> value) {
        headers = value == null ? new ArrayList<>() : new ArrayList<>(value);
    }
}
