// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.auditing.RehearsalAuditing
import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.authorization.AuthorizationManifestService
import io.cratis.arc.availability.AvailabilityService
import io.cratis.arc.rehearsals.RehearsalAccess
import io.cratis.arc.rehearsals.RehearsalModel
import io.cratis.arc.rehearsals.RehearsalSelection
import io.cratis.arc.rehearsals.Rehearsals
import io.cratis.arc.rehearsals.SelectionPurpose
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.MediaType
import org.springframework.web.HttpRequestHandler
import tools.jackson.databind.ObjectMapper

internal const val REHEARSALS_ROUTE = "/.cratis/rehearsals"
internal const val SELECTABLE_REHEARSALS_ROUTE = "/.cratis/rehearsals/selectable"
internal const val AVAILABILITY_MODEL_ROUTE = "/.cratis/availability/model"
internal const val AUTHORIZATION_ROUTE = "/.cratis/authorization"

/**
 * `GET /.cratis/rehearsals`: the declared rehearsals, their presets and, for the caller, whether it may select each one
 * (`selectable`, `not-available` or `forbidden`). Open in Development, authenticated elsewhere.
 */
internal class ArcRehearsalsHttpRequestHandler(
    private val rehearsals: Rehearsals,
    private val selection: RehearsalSelection?,
    private val isDevelopment: Boolean,
    private val principalFactory: ArcPrincipalFactory,
    private val tenantResolution: ArcTenantResolutionService,
    private val responses: ArcAsyncJsonResponses
) : HttpRequestHandler {
    override fun handleRequest(request: HttpServletRequest, response: HttpServletResponse) {
        val principal = principalFactory.create(request, emptyList())
        val tenant = tenantOf(tenantResolution, request, principal)
        responses.respond(request, response) {
            if (!isDevelopment && !principal.isAuthenticated) {
                ArcJsonResult(HttpServletResponse.SC_UNAUTHORIZED)
            } else {
                ArcJsonResult(
                    HttpServletResponse.SC_OK,
                    rehearsals.all.map { rehearsal ->
                        RehearsalModel.from(rehearsal, selection?.accessTo(principal, tenant, rehearsal) ?: RehearsalAccess.Forbidden)
                    }
                )
            }
        }
    }
}

/**
 * `GET /.cratis/rehearsals/selectable?purpose=select|revalidate&rehearsal=<Name>`: the rehearsals the caller may select and
 * how far it may override availability inside the one asked for, or why that one is refused (`refusal`). AuthProxy calls
 * it with the caller's identity to confirm a selection. It needs an authenticated caller and is mapped only when rehearsal
 * switching is allowed.
 */
internal class ArcSelectableRehearsalsHttpRequestHandler(
    private val selection: RehearsalSelection,
    private val auditing: RehearsalAuditing,
    private val principalFactory: ArcPrincipalFactory,
    private val tenantResolution: ArcTenantResolutionService,
    private val responses: ArcAsyncJsonResponses
) : HttpRequestHandler {
    override fun handleRequest(request: HttpServletRequest, response: HttpServletResponse) {
        val purpose = SelectionPurpose.fromWire(request.getParameter("purpose"))
        val requested = request.getParameter("rehearsal")
        val principal = principalFactory.create(request, emptyList())
        val tenant = tenantOf(tenantResolution, request, principal)
        responses.respond(request, response) {
            when {
                purpose == null -> ArcJsonResult(HttpServletResponse.SC_BAD_REQUEST)
                !principal.isAuthenticated -> ArcJsonResult(HttpServletResponse.SC_UNAUTHORIZED)
                else -> {
                    val selectable = selection.selectableFor(principal, tenant, requested)
                    auditing.selection(principal, tenant, purpose, requested, selectable)
                    ArcJsonResult(HttpServletResponse.SC_OK, selectable)
                }
            }
        }
    }
}

private fun tenantOf(tenantResolution: ArcTenantResolutionService, request: HttpServletRequest, principal: ArcPrincipal): String? = try {
    tenantResolution.resolve(request, principal).value
} catch (_: Exception) {
    null
}

/**
 * `GET /.cratis/availability/model`: the audiences the application declares, the entries availability overrides are
 * encoded against with their version, and the overrides of the request as far as the caller may apply them.
 */
internal class ArcAvailabilityModelHttpRequestHandler(
    private val service: AvailabilityService,
    private val isDevelopment: Boolean,
    private val principalFactory: ArcPrincipalFactory,
    private val objectMapper: ObjectMapper
) : HttpRequestHandler {
    override fun handleRequest(request: HttpServletRequest, response: HttpServletResponse) {
        noStore(response)
        if (!isDevelopment && !principalFactory.create(request, emptyList()).isAuthenticated) {
            response.status = HttpServletResponse.SC_UNAUTHORIZED
            return
        }
        writeJson(response, objectMapper, service.model(request.rehearsalContext()))
    }
}

/**
 * `GET /.cratis/authorization`: the roles the application declares and the roles, policies and anonymity of every command
 * and query, in the shape Arc on .NET answers. Open in Development, authenticated elsewhere.
 */
internal class ArcAuthorizationManifestHttpRequestHandler(
    private val service: AuthorizationManifestService,
    private val isDevelopment: Boolean,
    private val principalFactory: ArcPrincipalFactory,
    private val objectMapper: ObjectMapper
) : HttpRequestHandler {
    override fun handleRequest(request: HttpServletRequest, response: HttpServletResponse) {
        noStore(response)
        if (!isDevelopment && !principalFactory.create(request, emptyList()).isAuthenticated) {
            response.status = HttpServletResponse.SC_UNAUTHORIZED
            return
        }
        writeJson(response, objectMapper, service.manifest())
    }
}

private fun noStore(response: HttpServletResponse) {
    response.setHeader("Cache-Control", "no-store")
    response.setHeader("Pragma", "no-cache")
}

private fun writeJson(response: HttpServletResponse, objectMapper: ObjectMapper, value: Any) {
    response.status = HttpServletResponse.SC_OK
    response.contentType = MediaType.APPLICATION_JSON_VALUE
    objectMapper.writeValue(response.outputStream, value)
}
