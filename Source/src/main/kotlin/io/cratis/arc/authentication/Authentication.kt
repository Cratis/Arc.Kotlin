// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.authentication

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.java.launchStage
import java.util.concurrent.CompletionStage
import kotlinx.coroutines.CoroutineScope
import org.slf4j.LoggerFactory

/** Host-neutral authentication service. */
public interface Authentication {
    /** Whether any handlers are configured. */
    public val hasHandlers: Boolean

    /** Authenticates [context]. */
    public suspend fun handleAuthentication(context: AuthenticationRequestContext): AuthenticationResult
}

/**
 * Ordered handler chain in which the first handler that recognizes the request decides the outcome.
 *
 * A handler recognizes a request by either supplying a principal or rejecting the credentials. Both outcomes are
 * terminal: no later handler runs, so a rejection can never be overridden by a later success.
 * [AuthenticationResult.ANONYMOUS] is returned only when no handler recognized the request.
 */
public class DefaultAuthentication @JvmOverloads constructor(
    handlers: List<AuthenticationHandler>,
    transformations: List<ClaimsTransformation> = emptyList(),
    rolesProviders: List<RolesProvider> = emptyList()
) : Authentication {
    private val handlers: List<AuthenticationHandler> = java.util.List.copyOf(handlers)
    private val transformations: List<ClaimsTransformation> = java.util.List.copyOf(transformations)
    private val rolesProviders: List<RolesProvider> = java.util.List.copyOf(rolesProviders)

    override val hasHandlers: Boolean
        get() = handlers.isNotEmpty()

    override suspend fun handleAuthentication(context: AuthenticationRequestContext): AuthenticationResult {
        handlers.forEach { handler ->
            val result = handler.handleAuthentication(context)
            val principal = result.principal
            if (principal != null) {
                return if (transformations.isEmpty() && rolesProviders.isEmpty()) result else enrich(principal, context)
            }
            if (result.failure != null) return result
        }
        return AuthenticationResult.ANONYMOUS
    }

    private suspend fun enrich(initial: ArcPrincipal, context: AuthenticationRequestContext): AuthenticationResult {
        var principal = initial
        for (transformation in transformations) {
            val transformed = transformation.transform(principal, context)
            transformed.failure?.let { return refused(it) }
            val next = transformed.principal
            if (next == null || !next.isAuthenticated) {
                return refused(
                    AuthenticationFailure(
                        AuthenticationFailureReason.of("A claims transformation returned a principal that is not authenticated.")
                    )
                )
            }
            // A transformation enriches the represented user; who acts on its behalf stays unless it says otherwise.
            principal = if (next.actor == null && principal.actor != null && next.id == principal.id) next.withActor(principal.actor) else next
        }
        for (provider in rolesProviders) {
            val provided = provider.roles(principal, context)
            provided.failure?.let { return refused(it) }
            val added = provided.roles.orEmpty().filterNot(principal::isInRole)
            if (added.isNotEmpty()) {
                principal = ArcPrincipal(
                    name = principal.name,
                    isAuthenticated = principal.isAuthenticated,
                    roles = principal.roles + added,
                    id = principal.id,
                    claims = principal.claims,
                    authenticationScheme = principal.authenticationScheme,
                    actor = principal.actor
                )
            }
        }
        return AuthenticationResult.succeeded(principal)
    }

    // The reason is for the server log; the caller only learns that authentication failed.
    private fun refused(failure: AuthenticationFailure): AuthenticationResult {
        logger.warn(
            "A claims transformation or roles provider could not complete the principal: {}",
            failure.reasons.joinToString { it.value() }
        )
        return AuthenticationResult(failure = failure)
    }

    private companion object {
        private val logger = LoggerFactory.getLogger(DefaultAuthentication::class.java)
    }
}

public class AsyncAuthentication internal constructor(
    private val authentication: Authentication,
    private val coroutineScope: CoroutineScope
) {
    public companion object {
        /** Kotlin host-integration factory; Java callers should use JavaAsyncScope. */
        @JvmStatic
        @JvmSynthetic
        public fun fromCoroutineScope(
            authentication: Authentication,
            coroutineScope: CoroutineScope
        ): AsyncAuthentication = AsyncAuthentication(authentication, coroutineScope)
    }

    /** Authenticates [context] and propagates cancellation in both directions. */
    public fun handleAuthentication(context: AuthenticationRequestContext): CompletionStage<AuthenticationResult> =
        coroutineScope.launchStage { authentication.handleAuthentication(context) }
}
