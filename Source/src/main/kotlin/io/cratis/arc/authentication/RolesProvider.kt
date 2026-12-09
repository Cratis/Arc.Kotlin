// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.authentication

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.commands.await
import java.util.concurrent.CompletionStage

/**
 * Supplies the roles of an authenticated principal from the application's own source.
 *
 * The credential says who the caller is and may carry roles of its own. The roles an application actually grants
 * are its own business: a membership, an access projection, a directory. A roles provider returns them, and Arc
 * **adds** them to the roles the principal already has, without duplicates. Nothing the credential said is removed.
 *
 * A roles provider is a claims transformation that only adds roles, so it runs at the same moments: once per request
 * after authentication. Providers run in order, after the [ClaimsTransformation] implementations, each seeing the
 * roles the ones before added. Return [RolesResult.failed] when the roles cannot be determined. Arc caches nothing a
 * provider returns.
 */
public fun interface RolesProvider {
    /** Gets the roles to add to [principal], which has the roles it has so far. */
    public suspend fun roles(principal: ArcPrincipal, context: AuthenticationRequestContext): RolesResult
}

/** Java-friendly asynchronous [RolesProvider]. */
public fun interface AsyncRolesProvider {
    /** Gets the roles to add to [principal], which has the roles it has so far. */
    public fun roles(principal: ArcPrincipal, context: AuthenticationRequestContext): CompletionStage<RolesResult>
}

/** Adapts an [AsyncRolesProvider] to the suspending [RolesProvider] contract. */
public class AsyncRolesProviderAdapter(private val provider: AsyncRolesProvider) : RolesProvider {
    override suspend fun roles(principal: ArcPrincipal, context: AuthenticationRequestContext): RolesResult =
        provider.roles(principal, context).await()
}

/** Adapts this asynchronous roles provider to the suspending contract. */
public fun AsyncRolesProvider.asRolesProvider(): RolesProvider = AsyncRolesProviderAdapter(this)

/** The result of a [RolesProvider]: the roles to add, or the failure that refuses the request. */
public class RolesResult private constructor(
    public val roles: Set<String>?,
    public val failure: AuthenticationFailure?
) {
    public companion object {
        /** Adds [roles]. */
        @JvmStatic
        public fun provided(roles: Collection<String>): RolesResult = RolesResult(LinkedHashSet(roles), null)

        /** Refuses the request because the roles could not be determined. The [reason] is for the server log. */
        @JvmStatic
        public fun failed(reason: AuthenticationFailureReason): RolesResult =
            RolesResult(null, AuthenticationFailure(reason))
    }
}
