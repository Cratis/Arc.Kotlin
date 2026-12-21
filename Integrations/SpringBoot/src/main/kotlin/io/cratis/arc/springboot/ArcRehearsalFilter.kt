// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.auditing.RehearsalAuditing
import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.correlation.CorrelationIdResolver
import io.cratis.arc.http.ArcHttpStatusMapper
import io.cratis.arc.metadata.QueryDescriptor
import io.cratis.arc.queries.QueryCallerIdentity
import io.cratis.arc.results.QueryResult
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
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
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
 * A request that expects a different context than the one resolved is refused with 409 before it runs or is audited.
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
        if (refusedCallerIdentity(httpRequest, httpResponse)) return
        val cached = httpRequest.getAttribute(ArcRehearsalAttributes.RESOLUTION) as? RehearsalResolution
        if (cached != null) {
            if (admittedContext(httpRequest, httpResponse, cached) != null) chain.doFilter(request, response)
            return
        }

        val principal = principalFactory.create(httpRequest, emptyList())
        val roleEvidence = principalFactory.rehearsalRoleEvidence(httpRequest, principal, properties.switching.rehearsalRolesToResolve())
        val tenant = tenantOf(httpRequest, principal)
        val rehearsalRequest = RehearsalRequest(principal, headersOf(httpRequest), proofOf(httpRequest), tenant)
        val immediate = resolver.resolveWithoutPolicy(rehearsalRequest)
        if (immediate != null) {
            if (conclude(httpRequest, httpResponse, rehearsalRequest, immediate)) chain.doFilter(request, response)
            return
        }
        if (!httpRequest.isAsyncSupported) {
            logger.warn("A request to '{}' asked for a rehearsal the switching policy has to decide, but cannot be decided asynchronously", httpRequest.requestURI)
            refuse(httpResponse, RehearsalRefusal.NotPermitted)
            return
        }
        resolveAsynchronously(httpRequest, httpResponse, rehearsalRequest, roleEvidence)
    }

    // A caller without a usable identity is refused with 403 after authentication, before rehearsal can answer 403/409.
    private fun refusedCallerIdentity(request: HttpServletRequest, response: HttpServletResponse): Boolean {
        val query = request.getAttribute(CALLER_IDENTITY_QUERY_ATTRIBUTE) as? QueryDescriptor ?: return false
        if (QueryCallerIdentity.canResolve(query, principalFactory.create(request, emptyList()))) return false
        if (response.isCommitted) return true
        val correlationId = response.getHeader(properties.correlationHeader)?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            ?: CorrelationIdResolver.resolveOrCreate(request.getHeader(properties.correlationHeader))
        val result = QueryResult.unauthorized<Any?>(correlationId)
        response.status = ArcHttpStatusMapper.map(result).code
        response.contentType = "application/json"
        response.characterEncoding = StandardCharsets.UTF_8.name()
        response.setHeader(properties.correlationHeader, correlationId.toString())
        objectMapper.writeValue(response.outputStream, result)
        return true
    }

    private fun resolveAsynchronously(
        request: HttpServletRequest,
        response: HttpServletResponse,
        rehearsalRequest: RehearsalRequest,
        roleEvidence: CoroutineContext
    ) {
        val asyncContext = request.startAsync()
        asyncContext.timeout = properties.requestTimeout.toMillis()
        val job = coroutineScope.tryLaunch(start = CoroutineStart.LAZY) {
            try {
                val resolution = withContext(roleEvidence) { resolver.resolve(rehearsalRequest) }
                if (conclude(request, response, rehearsalRequest, resolution)) {
                    asyncContext.dispatch()
                } else {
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

    // Records the resolution on the request and writes any refusal; true when the request may continue.
    private fun conclude(
        request: HttpServletRequest,
        response: HttpServletResponse,
        rehearsalRequest: RehearsalRequest,
        resolution: RehearsalResolution
    ): Boolean {
        request.setAttribute(ArcRehearsalAttributes.RESOLUTION, resolution)
        val refusal = resolution.refusal
        if (refusal != null) {
            logger.warn(
                "A request to '{}' asked for the rehearsal '{}' and was refused: {}",
                request.requestURI,
                resolution.requestedRehearsal,
                refusal
            )
            auditing.refused(rehearsalRequest.principal, rehearsalRequest.tenantId, resolution.requestedRehearsal, refusal)
        }
        val context = admittedContext(request, response, resolution) ?: return false
        if (resolution.overridesDropped) {
            logger.info("A request to '{}' sent availability overrides it may not apply; they were dropped", request.requestURI)
        }
        request.setAttribute(ArcRehearsalAttributes.CONTEXT, context)
        auditing.admitted(rehearsalRequest.principal, rehearsalRequest.tenantId, context)
        return true
    }

    private fun admittedContext(
        request: HttpServletRequest,
        response: HttpServletResponse,
        resolution: RehearsalResolution
    ): RehearsalContext? {
        val context = resolution.context
        if (context == null) {
            refuse(response, resolution.refusal!!)
            return null
        }
        return context.takeUnless { refuseMismatch(request, response, it) }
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

    private fun refuseMismatch(request: HttpServletRequest, response: HttpServletResponse, context: RehearsalContext): Boolean {
        val values = request.getHeaders(RehearsalHeaders.EXPECTED_REHEARSAL)?.toList().orEmpty()
        if (values.isEmpty()) return false
        val effective = context.name?.value() ?: "production"
        if (values.singleOrNull()?.trim()?.equals(effective, ignoreCase = true) == true) return false

        writeRefusal(response, HttpServletResponse.SC_CONFLICT, mapOf("refusal" to "rehearsal-mismatch", "effective" to effective))
        return true
    }

    private fun refuse(response: HttpServletResponse, refusal: RehearsalRefusal) =
        writeRefusal(response, HttpServletResponse.SC_FORBIDDEN, mapOf("refusal" to refusal.wireName))

    private fun writeRefusal(response: HttpServletResponse, status: Int, body: Map<String, String>) {
        if (response.isCommitted) return
        response.status = status
        response.contentType = "application/json"
        response.characterEncoding = StandardCharsets.UTF_8.name()
        response.setHeader("Cache-Control", "no-store")
        objectMapper.writeValue(response.outputStream, body)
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
