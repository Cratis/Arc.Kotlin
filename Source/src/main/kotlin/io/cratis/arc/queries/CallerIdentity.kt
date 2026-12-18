// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.queries

/**
 * Marks a non-null `String` query parameter that is filled only from the authenticated caller.
 *
 * The parameter is never read from the request: a request value under its name is silently discarded, and the
 * parameter is absent from OpenAPI, generated proxies and metadata. A caller without a usable identity is
 * unauthorized and the query does not run. Any other parameter form fails code generation.
 */
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
public annotation class CallerIdentity(
    /** The identity part supplied to the parameter. */
    val part: CallerIdentityPart
)
