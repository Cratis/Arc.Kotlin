// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.auditing.RehearsalAuditing
import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.rehearsals.ForwardedRehearsalProof
import io.cratis.arc.rehearsals.RehearsalContext
import io.cratis.arc.rehearsals.RehearsalCoroutineContext
import io.cratis.arc.rehearsals.RehearsalHeaders
import io.cratis.arc.rehearsals.RehearsalRefusal
import io.cratis.arc.rehearsals.RehearsalRequest
import io.cratis.arc.rehearsals.RehearsalResolution
import io.cratis.arc.rehearsals.RehearsalResolver
import jakarta.servlet.AsyncEvent
import jakarta.servlet.AsyncListener
import jakarta.servlet.Filter
import jakarta.servlet.FilterChain
import jakarta.servlet.ServletRequest
import jakarta.servlet.ServletResponse
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.nio.charset.StandardCharsets
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import org.slf4j.LoggerFactory
import tools.jackson.databind.ObjectMapper

/** Stable servlet request attributes populated by Arc rehearsal admission. */
public object ArcRehearsalAttributes {
    /** The [RehearsalContext] an admitted request runs in. */
    @JvmField
    public val CONTEXT: String = "${ArcRehearsalAttributes::class.java.name}.context"

    internal val RESOLUTION: String = "${ArcRehearsalAttributes::class.java.name}.resolution"
}

/**
 * Admits every request into its rehearsal context after authentication, or refuses it with 403 and
 * `{"refusal": "..."}` when it asks for a rehearsal it may not run in. A refused request is never run in production instead.
 *
 * Most requests are decided at once. When the switching policy has to decide (a rehearsal asked for directly outside
 * Development), the request is decided asynchronously in the Arc application scope and dispatched again once admitted.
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
    private val coroutineScope: ArcApplicationCoroutineScope,
    private val objectMapper: ObjectMapper,
    private val properties: ArcProperties
) : Filter {
    override fun doFilter(request: ServletRequest, response: ServletResponse, chain: FilterChain) {
        val httpRequest = request as? HttpServletRequest ?: return chain.doFilter(request, response)
        val httpResponse = response as? HttpServletResponse ?: return chain.doFilter(request, response)
        val cached = httpRequest.getAttribute(ArcRehearsalAttributes.RESOLUTION) as? RehearsalResolution
        if (cached != null) {
            val refusal = cached.refusal
            if (refusal == null) chain.doFilter(request, response) else refuse(httpResponse, refusal)
            return
        }

        val principal = principalFactory.create(httpRequest, emptyList())
        val tenant = tenantOf(httpRequest, principal)
        val rehearsalRequest = RehearsalRequest(principal, headersOf(httpRequest), proofOf(httpRequest), tenant)
        val immediate = resolver.resolveWithoutPolicy(rehearsalRequest)
        if (immediate != null) {
            if (conclude(httpRequest, principal, tenant, immediate)) chain.doFilter(request, response) else refuse(httpResponse, immediate.refusal!!)
            return
        }
        if (!httpRequest.isAsyncSupported) {
            logger.warn("A request to '{}' asked for a rehearsal the switching policy has to decide, but cannot be decided asynchronously", httpRequest.requestURI)
            refuse(httpResponse, RehearsalRefusal.NotPermitted)
            return
        }
        resolveAsynchronously(httpRequest, httpResponse, principal, tenant, rehearsalRequest)
    }

    private fun resolveAsynchronously(
        request: HttpServletRequest,
        response: HttpServletResponse,
        principal: ArcPrincipal,
        tenant: String?,
        rehearsalRequest: RehearsalRequest
    ) {
        val asyncContext = request.startAsync()
        asyncContext.timeout = properties.requestTimeout.toMillis()
        val job = coroutineScope.tryLaunch(start = CoroutineStart.LAZY) {
            try {
                val resolution = resolver.resolve(rehearsalRequest)
                if (conclude(request, principal, tenant, resolution)) {
                    asyncContext.dispatch()
                } else {
                    refuse(response, resolution.refusal!!)
                    asyncContext.complete()
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                logger.error("The rehearsal of a request to '{}' could not be decided", request.requestURI, exception)
                request.setAttribute(ArcRehearsalAttributes.RESOLUTION, RehearsalResolution.refused(RehearsalRefusal.NotPermitted, null))
                refuse(response, RehearsalRefusal.NotPermitted)
                asyncContext.complete()
            }
        }
        if (job == null) {
            response.status = HttpServletResponse.SC_SERVICE_UNAVAILABLE
            response.setHeader("Retry-After", properties.overloadRetryAfterSeconds.toString())
            asyncContext.complete()
            return
        }
        asyncContext.addListener(CancelOnFailure(job))
        job.start()
    }

    // Records the resolution on the request; true when the request may continue.
    private fun conclude(request: HttpServletRequest, principal: ArcPrincipal, tenant: String?, resolution: RehearsalResolution): Boolean {
        request.setAttribute(ArcRehearsalAttributes.RESOLUTION, resolution)
        if (resolution.overridesDropped) {
            logger.info("A request to '{}' sent availability overrides it may not apply; they were dropped", request.requestURI)
        }
        val context = resolution.context
        if (context == null) {
            logger.warn(
                "A request to '{}' asked for the rehearsal '{}' and was refused: {}",
                request.requestURI,
                resolution.requestedRehearsal,
                resolution.refusal
            )
            auditing.refused(principal, tenant, resolution.requestedRehearsal, resolution.refusal!!)
            return false
        }
        request.setAttribute(ArcRehearsalAttributes.CONTEXT, context)
        auditing.admitted(principal, tenant, context)
        return true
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

    private fun refuse(response: HttpServletResponse, refusal: RehearsalRefusal) {
        if (response.isCommitted) return
        response.status = HttpServletResponse.SC_FORBIDDEN
        response.contentType = "application/json"
        response.characterEncoding = StandardCharsets.UTF_8.name()
        response.setHeader("Cache-Control", "no-store")
        objectMapper.writeValue(response.outputStream, mapOf("refusal" to refusal.wireName))
    }

    private class CancelOnFailure(private val job: Job) : AsyncListener {
        override fun onComplete(event: AsyncEvent) = Unit
        override fun onStartAsync(event: AsyncEvent) = Unit
        override fun onTimeout(event: AsyncEvent) {
            job.cancel(CancellationException("Deciding the rehearsal of the request timed out."))
        }

        override fun onError(event: AsyncEvent) {
            job.cancel(CancellationException("The request failed while its rehearsal was decided."))
        }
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
