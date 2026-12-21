// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.queries

/** Raised at registration when a caller-identity query parameter is not declared in the single supported form. */
public class InvalidCallerIdentityParameterException(
    /** The fully qualified query name. */
    public val queryName: String,
    /** The offending parameter name. */
    public val parameterName: String,
    reason: String
) : IllegalArgumentException("Query '$queryName' has an invalid caller-identity parameter '$parameterName': $reason")
