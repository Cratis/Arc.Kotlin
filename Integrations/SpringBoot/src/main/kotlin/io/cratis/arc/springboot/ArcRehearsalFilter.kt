// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.auditing.RehearsalAuditing
import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.rehearsals.ForwardedRehearsalProof
import io.cratis.arc.rehearsals.RehearsalContext
import io.cratis.arc.rehearsals.RehearsalCoroutineContext
import io.cratis.arc.rehearsals.RehearsalHeaders
import io.cratis.arc.rehearsals.RehearsalRequest
import io.cratis.arc.rehearsals.RehearsalResolution
import io.cratis.arc.rehearsals.RehearsalResolver
import jakarta.servlet.Filter
import jakarta.servlet.FilterChain
import jakarta.servlet.ServletRequest
import jakarta.servlet.ServletResponse
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.nio.charset.StandardCharsets
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import org.slf4j.LoggerFactory

/** Stable servlet request attributes populated by Arc rehearsal admission. */
public object ArcRehearsalAttributes {
    /** The [RehearsalContext] an admitted request runs in. */
    @JvmField
    public val CONTEXT: String = "${ArcRehearsalAttributes::class.java.name}.context"

    internal val RESOLUTION: String = "${ArcRehearsalAttributes::class.java.name}.resolution"
}

/**
 * Admits every request into its rehearsal context after authentication, or refuses it with 403 when it asks for a rehearsal
 * it may not run in. A refused request is never run in production instead.
 *
 * When an [ArcRehearsalProofVerifier] proves the request came through AuthProxy, the rehearsal, overrides and override
 * permission AuthProxy wrote are trusted as written.
 */
internal class ArcRehearsalFilter(
    private val resolver: RehearsalResolver,
    private val auditing: RehearsalAuditing,
    private val principalFactory: ArcPrincipalFactory,
    private val tenantResolution: ArcTenantResolutionService,
    private val proofVerifier: ArcRehearsalProofVerifier?,
    private val properties: ArcProperties
) : Filter {
    override fun doFilter(request: ServletRequest, response: ServletResponse, chain: FilterChain) {
        val httpRequest = request as? HttpServletRequest ?: return chain.doFilter(request, response)
        val httpResponse = response as? HttpServletResponse ?: return chain.doFilter(request, response)
        val cached = httpRequest.getAttribute(ArcRehearsalAttributes.RESOLUTION) as? RehearsalResolution
        if (cached != null) {
            if (cached.isAccepted) chain.doFilter(request, response) else refuse(httpResponse)
            return
        }

        val switching = properties.switching
        val principal = principalFactory.create(httpRequest, switching.rehearsalRoles + switching.overrideRoles)
        val resolution = resolver.resolve(RehearsalRequest(principal, headersOf(httpRequest), proofOf(httpRequest)))
        httpRequest.setAttribute(ArcRehearsalAttributes.RESOLUTION, resolution)
        if (resolution.overridesDropped) {
            logger.info("A request to '{}' sent availability overrides it may not apply; they were dropped", httpRequest.requestURI)
        }
        val context = resolution.context
        if (context == null) {
            logger.warn(
                "A request to '{}' asked for the rehearsal '{}' and was refused: {}",
                httpRequest.requestURI,
                resolution.requestedRehearsal,
                resolution.refusal
            )
            refuse(httpResponse)
            return
        }
        httpRequest.setAttribute(ArcRehearsalAttributes.CONTEXT, context)
        auditing.admitted(principal, tenantOf(httpRequest, principal), context)
        chain.doFilter(request, response)
    }

    // A verifier that fails proves nothing.
    private fun proofOf(request: HttpServletRequest): ForwardedRehearsalProof? = try {
        proofVerifier?.verify(request)
    } catch (error: Exception) {
        logger.warn("The forwarded rehearsal proof of a request to '{}' could not be verified", request.requestURI, error)
        null
    }

    private fun headersOf(request: HttpServletRequest): Map<String, List<String>> =
        listOf(RehearsalHeaders.REHEARSAL, RehearsalHeaders.AVAILABILITY_OVERRIDES).associateWith { name ->
            request.getHeaders(name)?.toList().orEmpty()
        }

    private fun tenantOf(request: HttpServletRequest, principal: ArcPrincipal): String? = try {
        tenantResolution.resolve(request, principal).value
    } catch (_: Exception) {
        null
    }

    private fun refuse(response: HttpServletResponse) {
        if (response.isCommitted) return
        response.status = HttpServletResponse.SC_FORBIDDEN
        response.contentType = "text/plain"
        response.characterEncoding = StandardCharsets.UTF_8.name()
        response.writer.write("Forbidden")
    }

    private companion object {
        val logger = LoggerFactory.getLogger(ArcRehearsalFilter::class.java)
    }
}

/** The rehearsal context of an admitted request, or production. */
internal fun HttpServletRequest.rehearsalContext(): RehearsalContext =
    getAttribute(ArcRehearsalAttributes.CONTEXT) as? RehearsalContext ?: RehearsalContext.PRODUCTION

/** The coroutine context that carries the rehearsal of an admitted request into its work. */
internal fun HttpServletRequest.rehearsalCoroutineContext(): CoroutineContext =
    (getAttribute(ArcRehearsalAttributes.CONTEXT) as? RehearsalContext)?.let(::RehearsalCoroutineContext) ?: EmptyCoroutineContext
