// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.authentication.Authentication
import io.cratis.arc.authentication.AuthenticationRequestContext
import io.cratis.arc.authentication.AuthenticationResult
import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.commands.CommandHandlerRegistry
import io.cratis.arc.identity.IdentityConstants
import io.cratis.arc.metadata.EndpointRouteHelper
import io.cratis.arc.metadata.QueryDescriptor
import io.cratis.arc.queries.QueryCallerIdentity
import io.cratis.arc.queries.QueryPerformerRegistry
import io.cratis.arc.tenancy.TenantId
import jakarta.servlet.AsyncEvent
import jakarta.servlet.AsyncListener
import jakarta.servlet.Filter
import jakarta.servlet.FilterChain
import jakarta.servlet.ServletRequest
import jakarta.servlet.ServletResponse
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.nio.charset.StandardCharsets
import java.security.Principal
import java.util.Locale
import io.cratis.arc.correlation.CorrelationIdResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.springframework.http.server.PathContainer
import org.springframework.web.servlet.HandlerExecutionChain
import org.springframework.web.servlet.handler.SimpleUrlHandlerMapping
import org.springframework.web.util.ServletRequestPathUtils
import org.springframework.web.util.UrlPathHelper
import tools.jackson.databind.ObjectMapper

/** The direct lookup key used by Spring MVC's parsed-path handler mappings. */
internal fun PathContainer.springLookupPath(): String = UrlPathHelper.defaultInstance.removeSemicolonContent(value())

/** The [io.cratis.arc.metadata.QueryDescriptor] of a request to a caller-identity query, recorded for the filters after authentication. */
internal const val CALLER_IDENTITY_QUERY_ATTRIBUTE = "io.cratis.arc.springboot.authentication.callerIdentityQuery"

/** Stable servlet request attributes populated by Arc authentication. */
public object ArcAuthenticationAttributes {
    /** [AuthenticationResult] captured before an Arc endpoint is dispatched. */
    @JvmField
    public val RESULT: String = "${ArcAuthenticationAttributes::class.java.name}.result"

    /** [ArcPrincipal] supplied by the successful authentication handler. */
    @JvmField
    public val PRINCIPAL: String = "${ArcAuthenticationAttributes::class.java.name}.principal"
}

internal class ArcAuthenticationFilter(
    private val authentication: Authentication,
    private val principalFactory: ArcPrincipalFactory,
    private val commandHandlers: CommandHandlerRegistry,
    private val queryPerformers: QueryPerformerRegistry,
    private val coroutineScope: ArcApplicationCoroutineScope,
    private val properties: ArcProperties,
    objectMapper: ObjectMapper
) : Filter {
    private val endpointMatcher = ArcAuthenticationEndpointMatcher(commandHandlers, queryPerformers, properties, objectMapper)

    override fun doFilter(request: ServletRequest, response: ServletResponse, chain: FilterChain) {
        val httpRequest = request as? HttpServletRequest ?: return chain.doFilter(request, response)
        val httpResponse = response as? HttpServletResponse ?: return chain.doFilter(request, response)
        val endpoint = try {
            endpointMatcher.endpoint(httpRequest)
        } catch (_: ArcRequestBodyTooLargeException) {
            httpResponse.status = HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE
            return
        } catch (_: SseSubscribeQueryNameMismatchException) {
            httpResponse.status = HttpServletResponse.SC_BAD_REQUEST
            return
        } catch (_: IllegalArgumentException) {
            // Never dispatch a path that could not be resolved for authentication.
            httpResponse.sendError(HttpServletResponse.SC_BAD_REQUEST)
            return
        } ?: return chain.doFilter(request, response)
        val correlationId = CorrelationIdResolver.resolveOrCreate(
            httpRequest.getHeader(properties.correlationHeader)
        )
        httpResponse.setHeader(properties.correlationHeader, correlationId.toString())
        // An anonymous caller of a caller-identity query is not challenged: it is refused with 403 right after authentication.
        endpoint.callerIdentityQuery?.let { httpRequest.setAttribute(CALLER_IDENTITY_QUERY_ATTRIBUTE, it) }
        if (!authentication.hasHandlers || endpoint.literalAnonymous) {
            chain.doFilter(request, response)
            return
        }
        if (httpRequest.getAttribute(AUTHENTICATION_DISPATCHED_ATTRIBUTE) == true ||
            (httpRequest.getAttribute(ArcAuthenticationAttributes.PRINCIPAL) as? ArcPrincipal)?.isAuthenticated == true
        ) {
            // Authenticated already: by Arc on an earlier dispatch, or by the verified forwarded identity.
            chain.doFilter(authenticatedRequest(httpRequest), response)
            return
        }
        if (!httpRequest.isAsyncSupported) {
            // Arc cannot authenticate here, so a caller-identity query has no identity to read: refused with 403, fail closed.
            if (endpoint.callerIdentityQuery != null) {
                writeForbidden(httpResponse, correlationId.toString())
                return
            }
            writeUnauthorized(httpResponse, correlationId.toString())
            return
        }

        val context = captureContext(httpRequest)
        val asyncContext = httpRequest.startAsync()
        asyncContext.timeout = properties.requestTimeout.toMillis()
        val job = coroutineScope.tryLaunch(start = CoroutineStart.LAZY) {
            try {
                val result = authentication.handleAuthentication(context)
                httpRequest.setAttribute(ArcAuthenticationAttributes.RESULT, result)
                result.principal?.let { httpRequest.setAttribute(ArcAuthenticationAttributes.PRINCIPAL, it) }
                // An anonymous caller of a caller-identity query is dispatched to be refused with 403; rejected credentials stay terminal.
                val anonymousCallerIdentityQuery = endpoint.callerIdentityQuery != null && result.failure == null
                if (result.isAuthenticated || endpoint.allowAnonymous || anonymousCallerIdentityQuery) {
                    httpRequest.setAttribute(AUTHENTICATION_DISPATCHED_ATTRIBUTE, true)
                    asyncContext.dispatch()
                } else {
                    writeUnauthorized(httpResponse, correlationId.toString())
                    asyncContext.complete()
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                writeUnauthorized(httpResponse, correlationId.toString())
                asyncContext.complete()
            }
        }
        if (job == null) {
            writeServiceUnavailable(httpResponse, correlationId.toString())
            asyncContext.complete()
            return
        }
        asyncContext.addListener(AuthenticationAsyncListener(job))
        job.start()
    }

    private fun captureContext(request: HttpServletRequest): AuthenticationRequestContext {
        val headers = request.headerNames.toList().associateWith { name -> request.getHeaders(name).toList() }
        val cookies = request.cookies.orEmpty()
            .asSequence()
            .filterNot { cookie -> cookie.name == IdentityConstants.IDENTITY_COOKIE_NAME }
            .associate { cookie -> cookie.name to cookie.value }
        val principal = principalFactory.create(request, emptyList())
        val configuredHeader = properties.tenancy.headerName?.takeIf(String::isNotBlank) ?: properties.tenantHeader
        val tenant = headers.entries.firstOrNull { (name, _) -> name.equals(configuredHeader, ignoreCase = true) }
            ?.value?.firstOrNull()?.takeIf(String::isNotBlank)?.let(TenantId::of)
        return AuthenticationRequestContext(headers, cookies, principal, tenant)
    }

    private fun authenticatedRequest(request: HttpServletRequest): HttpServletRequest {
        val principal = request.getAttribute(ArcAuthenticationAttributes.PRINCIPAL) as? ArcPrincipal ?: return request
        return object : jakarta.servlet.http.HttpServletRequestWrapper(request) {
            override fun getUserPrincipal(): Principal = Principal { principal.name ?: principal.id }
            override fun getRemoteUser(): String = principal.name ?: principal.id
            override fun isUserInRole(role: String): Boolean = principal.isInRole(role)
        }
    }

    private fun writeServiceUnavailable(response: HttpServletResponse, correlationId: String) {
        if (response.isCommitted) return
        response.reset()
        response.setHeader(properties.correlationHeader, correlationId)
        response.status = HttpServletResponse.SC_SERVICE_UNAVAILABLE
        response.setHeader("Retry-After", properties.overloadRetryAfterSeconds.toString())
        response.contentType = "text/plain"
        response.characterEncoding = StandardCharsets.UTF_8.name()
        response.writer.write(SERVICE_UNAVAILABLE_RESPONSE)
        response.writer.flush()
    }

    private fun writeForbidden(response: HttpServletResponse, correlationId: String) {
        if (response.isCommitted) return
        response.reset()
        response.setHeader(properties.correlationHeader, correlationId)
        response.status = HttpServletResponse.SC_FORBIDDEN
    }

    private fun writeUnauthorized(response: HttpServletResponse, correlationId: String) {
        if (response.isCommitted) return
        response.reset()
        response.setHeader(properties.correlationHeader, correlationId)
        response.status = HttpServletResponse.SC_UNAUTHORIZED
        response.contentType = "text/plain"
        response.characterEncoding = StandardCharsets.UTF_8.name()
        response.writer.write(UNAUTHORIZED_RESPONSE)
        response.writer.flush()
    }

    private class AuthenticationAsyncListener(private val job: Job) : AsyncListener {
        override fun onComplete(event: AsyncEvent) = Unit
        override fun onStartAsync(event: AsyncEvent) = Unit
        override fun onTimeout(event: AsyncEvent) {
            job.cancel(CancellationException("Arc authentication timed out."))
        }

        override fun onError(event: AsyncEvent) {
            job.cancel(CancellationException("Arc authentication servlet request failed."))
        }
    }
}

private class ArcAuthenticationEndpointMatcher(
    private val commandHandlers: CommandHandlerRegistry,
    private val queryPerformers: QueryPerformerRegistry,
    private val properties: ArcProperties,
    private val objectMapper: ObjectMapper
) {
    @Volatile
    private var cache: RouteCache? = null

    fun endpoint(request: HttpServletRequest): AuthenticationEndpoint? {
        val endpoint = routes().endpoint(request) ?: return null
        val query = when (endpoint.sseSubscription) {
            SseSubscription.INITIAL -> initialSseCallerIdentityQuery(request)
            SseSubscription.TWO_STEP -> request.sseSubscribeBody(objectMapper, properties.maximumRequestBodyBytes)
                ?.sseSubscribeCallerIdentityPerformer(queryPerformers)?.descriptor
            null -> null
        } ?: return endpoint
        return endpoint.copy(allowAnonymous = false, callerIdentityQuery = query)
    }

    private fun initialSseCallerIdentityQuery(request: HttpServletRequest): QueryDescriptor? {
        val settings = properties.observableQueries
        if (!settings.isSingleRequestSubscribe) return null
        val values = request.getParameterValues(INITIAL_SSE_SUBSCRIPTION_PARAMETER) ?: return null
        if (!request.trustsInitialSubscription(settings.allowedOrigins) || values.exceedsInitialSubscriptionLimit()) return null
        return objectMapper.readInitialSseSubscriptionTree(values.joinToString(","))
            ?.initialSseCallerIdentityPerformer(queryPerformers)?.descriptor
    }

    private fun routes(): AuthenticationRouteMapping {
        val commandVersion = commandHandlers.version
        val queryVersion = queryPerformers.version
        cache?.takeIf { it.commandVersion == commandVersion && it.queryVersion == queryVersion }?.let { return it.routes }
        return synchronized(this) {
            cache?.takeIf { it.commandVersion == commandVersion && it.queryVersion == queryVersion }?.routes
                ?: build(commandVersion, queryVersion).also { cache = it }.routes
        }
    }

    private fun build(commandVersion: Long, queryVersion: Long): RouteCache {
        val options = properties.endpoints.toOptions()
        val literalAnonymous = AuthenticationEndpoint(true, true)
        val connectionAnonymous = AuthenticationEndpoint(true, false)
        val authenticated = AuthenticationEndpoint(false, false)
        val routes = linkedMapOf(
            RouteKey("GET", QUERY_HEALTH_ROUTE) to authenticated,
            RouteKey("QUERY", QUERY_HEALTH_ROUTE) to authenticated,
            RouteKey("GET", USERS_ROUTE) to literalAnonymous,
            RouteKey("GET", TENANTS_ROUTE) to literalAnonymous,
            RouteKey("GET", CONTEXT_ROUTE) to literalAnonymous,
            RouteKey("GET", IDENTITY_SCHEMA_ROUTE_VALUE) to literalAnonymous,
            RouteKey("GET", IDENTITY_ROUTE_VALUE) to authenticated,
            RouteKey("GET", REHEARSALS_ROUTE) to connectionAnonymous,
            RouteKey("GET", SELECTABLE_REHEARSALS_ROUTE) to authenticated,
            RouteKey("GET", AVAILABILITY_MODEL_ROUTE) to connectionAnonymous,
            RouteKey("GET", OBSERVABLE_QUERY_WS_ROUTE) to connectionAnonymous,
            RouteKey("GET", OBSERVABLE_QUERY_SSE_ROUTE) to connectionAnonymous.copy(sseSubscription = SseSubscription.INITIAL),
            RouteKey("POST", OBSERVABLE_QUERY_SSE_SUBSCRIBE_ROUTE) to connectionAnonymous.copy(sseSubscription = SseSubscription.TWO_STEP),
            RouteKey("POST", OBSERVABLE_QUERY_SSE_UNSUBSCRIBE_ROUTE) to connectionAnonymous
        )
        routes.putAll(introspectionRoutes(literalAnonymous, connectionAnonymous))
        val handlers = commandHandlers.snapshot()
        val commandCounts = handlers.groupingBy { handler ->
            handler.metadata.location.drop(options.segmentsToSkipForRoute).joinToString(".")
        }.eachCount()
        handlers.forEach { handler ->
            val namespace = handler.metadata.location.drop(options.segmentsToSkipForRoute).joinToString(".")
            val endpoint = AuthenticationEndpoint(handler.allowsAnonymous, false)
            val route = EndpointRouteHelper.commandRoute(handler.metadata, options, (commandCounts[namespace] ?: 0) > 1)
            routes[RouteKey("POST", route)] = endpoint
            routes[RouteKey("POST", if (route == "/") "/validate" else "$route/validate")] = endpoint
        }
        queryRoutes(queryPerformers.snapshot(), options).forEach { (performer, route) ->
            val endpoint = AuthenticationEndpoint(
                performer.allowsAnonymous,
                false,
                performer.descriptor.takeIf(QueryCallerIdentity::isDeclaredBy)
            )
            routes[RouteKey("GET", route)] = endpoint
            if (properties.endpoints.isEnableQueryHttpMethod) {
                routes[RouteKey("QUERY", route)] = endpoint
            }
        }
        return RouteCache(commandVersion, queryVersion, AuthenticationRouteMapping(routes))
    }

    private data class RouteCache(
        val commandVersion: Long,
        val queryVersion: Long,
        val routes: AuthenticationRouteMapping
    )

    private fun introspectionRoutes(
        literalAnonymous: AuthenticationEndpoint,
        connectionAnonymous: AuthenticationEndpoint,
    ): Map<RouteKey, AuthenticationEndpoint> {
        if (!properties.introspection.isEnabled) return emptyMap()
        // Let the handler enforce discovery access using either Arc or host authentication.
        val catalogs = if (properties.introspection.roles == null) literalAnonymous else connectionAnonymous
        return mapOf(
            RouteKey("GET", COMMANDS_INTROSPECTION_ROUTE) to catalogs,
            RouteKey("GET", QUERIES_INTROSPECTION_ROUTE) to catalogs,
            RouteKey("GET", AUTHORIZATION_ROUTE) to connectionAnonymous,
        )
    }

    private data class RouteKey(val method: String, val path: String)

    /** Uses the same path selection as Arc MVC, then looks up security for the selected path's verb. */
    private class AuthenticationRouteMapping(routes: Map<RouteKey, AuthenticationEndpoint>) : SimpleUrlHandlerMapping() {
        init {
            val handlers = routes.entries.groupBy { it.key.path }.mapValues { (_, entries) ->
                EndpointsByMethod(entries.associate { (key, endpoint) -> key.method to endpoint })
            }
            registerHandlers(handlers)
        }

        override fun initLookupPath(request: HttpServletRequest): String =
            ServletRequestPathUtils.parseAndCache(request).pathWithinApplication().springLookupPath()

        fun endpoint(request: HttpServletRequest): AuthenticationEndpoint? {
            val previousPath = if (ServletRequestPathUtils.hasParsedRequestPath(request)) {
                ServletRequestPathUtils.getParsedRequestPath(request)
            } else null
            val match = try {
                getHandlerInternal(request) as HandlerExecutionChain?
            } finally {
                ServletRequestPathUtils.setParsedRequestPath(previousPath, request)
            }
            return (match?.handler as EndpointsByMethod?)?.endpoints?.get(request.method.uppercase(Locale.ROOT))
        }

        private class EndpointsByMethod(val endpoints: Map<String, AuthenticationEndpoint>)
    }
}

private data class AuthenticationEndpoint(
    val allowAnonymous: Boolean,
    val literalAnonymous: Boolean,
    val callerIdentityQuery: QueryDescriptor? = null,
    val sseSubscription: SseSubscription? = null
)

private enum class SseSubscription { INITIAL, TWO_STEP }

private const val AUTHENTICATION_DISPATCHED_ATTRIBUTE = "io.cratis.arc.springboot.authentication.dispatched"

/**
 * Observable query health. It reports connection and subscription identifiers, remote addresses, user agents, and
 * user identities, so it requires an authenticated caller whenever authentication handlers are configured. It is a
 * diagnostics endpoint, not a container liveness probe.
 */
private const val QUERY_HEALTH_ROUTE = "/.cratis/queries/health"
private const val IDENTITY_ROUTE_VALUE = "/.cratis/me"
private const val IDENTITY_SCHEMA_ROUTE_VALUE = "/.cratis/identity-details/schema"
private const val UNAUTHORIZED_RESPONSE = "Unauthorized"
private const val SERVICE_UNAVAILABLE_RESPONSE = "Service Unavailable"
