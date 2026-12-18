// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.queries

/** Raised when a caller-identity query parameter is invoked without a usable authenticated identity; always unauthorized. */
public class CallerIdentityUnavailableException(
    /** The name of the query parameter that could not be resolved. */
    public val parameterName: String
) : RuntimeException("The caller identity for query parameter '$parameterName' is not available.")
