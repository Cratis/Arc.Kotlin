// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.authentication

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.commands.await
import java.util.concurrent.CompletionStage

/**
 * Enriches the authenticated principal before anything uses it.
 *
 * An [AuthenticationHandler] says who the caller is: the first handler that recognizes the request decides, and
 * handlers do not combine. A claims transformation is what the application adds on top of that, whichever handler
 * authenticated the caller: the roles it keeps in its own store, a tenant, a claim derived from another. It is the
 * counterpart of ASP.NET Core's `IClaimsTransformation` and of the claims transformation of Arc for .NET,
 * TypeScript, Go, Python and Elixir.
 *
 * Transformations run once per request after a handler authenticated the caller, in order, each receiving what the
 * one before returned. They never run for an anonymous caller or after a failed authentication. [RolesProvider]
 * implementations run after them. Return [ClaimsTransformationResult.failed] when the principal cannot be completed:
 * the request is refused as not authenticated and the caller never continues with fewer roles than they have. A
 * principal that is not authenticated is refused the same way. A thrown exception is a server failure. Nothing a
 * transformation returns is cached; the source it reads decides how fresh its answer is.
 */
public fun interface ClaimsTransformation {
    /** Transforms the authenticated [principal]. */
    public suspend fun transform(
        principal: ArcPrincipal,
        context: AuthenticationRequestContext
    ): ClaimsTransformationResult
}

/** Java-friendly asynchronous [ClaimsTransformation]. */
public fun interface AsyncClaimsTransformation {
    /** Transforms the authenticated [principal]. */
    public fun transform(
        principal: ArcPrincipal,
        context: AuthenticationRequestContext
    ): CompletionStage<ClaimsTransformationResult>
}

/** Adapts an [AsyncClaimsTransformation] to the suspending [ClaimsTransformation] contract. */
public class AsyncClaimsTransformationAdapter(
    private val transformation: AsyncClaimsTransformation
) : ClaimsTransformation {
    override suspend fun transform(
        principal: ArcPrincipal,
        context: AuthenticationRequestContext
    ): ClaimsTransformationResult = transformation.transform(principal, context).await()
}

/** Adapts this asynchronous claims transformation to the suspending contract. */
public fun AsyncClaimsTransformation.asClaimsTransformation(): ClaimsTransformation =
    AsyncClaimsTransformationAdapter(this)

/** The result of a [ClaimsTransformation]: the principal to continue with, or the failure that refuses the request. */
public class ClaimsTransformationResult private constructor(
    public val principal: ArcPrincipal?,
    public val failure: AuthenticationFailure?
) {
    public companion object {
        /** Continues with [principal]. */
        @JvmStatic
        public fun succeeded(principal: ArcPrincipal): ClaimsTransformationResult =
            ClaimsTransformationResult(principal, null)

        /** Refuses the request because the principal could not be completed. The [reason] is for the server log. */
        @JvmStatic
        public fun failed(reason: AuthenticationFailureReason): ClaimsTransformationResult =
            ClaimsTransformationResult(null, AuthenticationFailure(reason))
    }
}
