// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.openapi.springboot

import io.cratis.arc.artifacts.ArcArtifactModule
import io.cratis.arc.metadata.ParameterDescriptor
import io.cratis.arc.metadata.QueryDescriptor
import io.cratis.arc.metadata.QueryParameterSource
import io.cratis.arc.metadata.RouteOptions
import io.cratis.arc.metadata.TypeShapeDescriptor
import io.cratis.arc.queries.FullyQualifiedQueryName
import io.cratis.arc.queries.QueryContext
import io.cratis.arc.queries.QueryHttpMethodType
import io.cratis.arc.queries.QueryPerformer
import io.cratis.arc.queries.QueryTransportType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

internal class ArcOpenApiCallerIdentityTests {
    @Test
    fun `caller identity parameters are absent from the OpenAPI document while client parameters remain`() {
        val openApi = ArcOpenApiGenerator().generate(listOf(CallerModule())).openApi
        val names = requireNotNull(openApi.paths["/caller/mine"]?.get).parameters.orEmpty().map { it.name }

        assertEquals(listOf("count"), names)
        assertFalse(openApi.toString().contains("callerId"))
        assertFalse(openApi.toString().contains("callerName"))
    }

    private class CallerModule : ArcArtifactModule(commandHandlers = emptyList(), queryPerformers = listOf(CallerPerformer))

    private object CallerPerformer : QueryPerformer {
        override val descriptor = QueryDescriptor(
            "mine",
            "sample.caller.Mine",
            "kotlin.String",
            listOf(
                ParameterDescriptor("count", TypeShapeDescriptor.value("kotlin.Int"), QueryParameterSource.CLIENT),
                ParameterDescriptor("callerId", TypeShapeDescriptor.value("kotlin.String"), QueryParameterSource.CALLER_IDENTITY_ID),
                ParameterDescriptor("callerName", TypeShapeDescriptor.value("kotlin.String"), QueryParameterSource.CALLER_IDENTITY_USER_NAME)
            ),
            RouteOptions("/caller/mine"),
            explicitPath = "/caller/mine",
            queryHttpMethod = QueryHttpMethodType.GET,
            transport = QueryTransportType.REQUEST_RESPONSE
        )
        override val fullyQualifiedName = FullyQualifiedQueryName(descriptor.fullyQualifiedName)
        override suspend fun perform(context: QueryContext): Any? = null
    }
}
