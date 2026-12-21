// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.queries

/** Which part of the authenticated caller's identity a [CallerIdentity] query parameter receives. */
public enum class CallerIdentityPart {
    /** The caller's subject, read from the `sub` claim. */
    ID,

    /** The caller's user name, read from the `preferred_username` claim and falling back to the principal name. */
    USER_NAME
}
