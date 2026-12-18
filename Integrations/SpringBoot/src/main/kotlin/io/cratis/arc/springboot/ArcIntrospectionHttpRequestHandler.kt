// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.MediaType
import org.springframework.web.HttpRequestHandler
import tools.jackson.databind.ObjectMapper

internal const val COMMANDS_INTROSPECTION_ROUTE = "/.cratis/commands"
internal const val QUERIES_INTROSPECTION_ROUTE = "/.cratis/queries"
internal const val AUTHORIZATION_ROUTE = "/.cratis/authorization"

internal class ArcIntrospectionHttpRequestHandler(
    private val content: () -> Any,
    private val principalFactory: ArcPrincipalFactory,
    private val roles: List<String>,
    private val authenticateByDefault: Boolean,
    private val noStore: Boolean,
    private val objectMapper: ObjectMapper,
) : HttpRequestHandler {
    override fun handleRequest(request: HttpServletRequest, response: HttpServletResponse) {
        if (noStore || roles.isNotEmpty()) {
            response.setHeader("Cache-Control", "no-store")
            response.setHeader("Pragma", "no-cache")
        }
        if (authenticateByDefault || roles.isNotEmpty()) {
            val principal = principalFactory.create(request, roles)
            if (!principal.isAuthenticated) {
                response.status = HttpServletResponse.SC_UNAUTHORIZED
                return
            }
            if (roles.isNotEmpty() && roles.none(principal::isInRole)) {
                response.status = HttpServletResponse.SC_FORBIDDEN
                return
            }
        }
        response.status = HttpServletResponse.SC_OK
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        objectMapper.writeValue(response.outputStream, content())
    }
}
