// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.queries

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.commands.ServiceResolver
import io.cratis.arc.identity.IdentityClaim
import io.cratis.arc.metadata.ParameterDescriptor
import io.cratis.arc.metadata.QueryDescriptor
import io.cratis.arc.metadata.QueryParameterSource
import io.cratis.arc.metadata.SequenceKind
import io.cratis.arc.metadata.TypeShapeDescriptor
import io.cratis.arc.results.QueryResult
import java.util.UUID
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

internal class QueryCallerIdentityTest {
    private val correlationId = UUID.fromString("da4ac350-cf54-4ced-8da2-0399ed40b9cc")
    private val name = FullyQualifiedQueryName("io.cratis.Orders.mine")
    private val services = object : ServiceResolver {
        override fun <T : Any> resolve(type: Class<T>): T? = null
    }

    private fun principal(vararg claims: Pair<String, String>, name: String? = "alice", authenticated: Boolean = true) =
        ArcPrincipal(name, authenticated, emptySet(), "never-used-id", claims.map { IdentityClaim(it.first, it.second) })

    private fun options(principal: ArcPrincipal) = QueryExecutionOptions(correlationId, principal, services)

    // S1 / S2 / S4 / L4: resolution

    @Test
    fun `an anonymous caller is unauthorized and the query is not invoked even when a required argument is missing`() = runBlocking {
        val performer = performer()
        val result = pipeline(performer).perform(
            QueryRequest(name, mapOf("callerId" to "spoofed")),
            options(principal("sub" to "x", authenticated = false))
        )

        assertFalse(result.isAuthorized)
        assertEquals(0, performer.invocations)
    }

    @Test
    fun `a caller without a sub claim is unauthorized and never falls back to the principal id`() = runBlocking {
        val performer = performer()
        val result = pipeline(performer).perform(QueryRequest(name, mapOf("count" to 1)), options(principal(name = "alice")))

        assertFalse(result.isAuthorized)
        assertEquals(0, performer.invocations)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", " ", "\t  "])
    fun `a blank sub claim counts as missing`(blank: String) = runBlocking {
        val performer = performer()
        val result = pipeline(performer).perform(QueryRequest(name), options(principal("sub" to blank)))

        assertFalse(result.isAuthorized)
        assertEquals(0, performer.invocations)
    }

    @Test
    fun `identity values are injected exactly as carried and user name prefers the preferred_username claim`() {
        val caller = principal("sub" to "  s-1  ", "preferred_username" to " pref ", name = "fallback")

        assertEquals("  s-1  ", QueryCallerIdentity.resolve(caller, CallerIdentityPart.ID))
        assertEquals(" pref ", QueryCallerIdentity.resolve(caller, CallerIdentityPart.USER_NAME))
        assertEquals(" alice ", QueryCallerIdentity.resolve(principal("sub" to "s", name = " alice "), CallerIdentityPart.USER_NAME))
    }

    @Test
    fun `user name falls back to the principal name when preferred_username is absent or blank`() {
        assertEquals(
            "alice",
            QueryCallerIdentity.resolve(principal("preferred_username" to "  ", name = "alice"), CallerIdentityPart.USER_NAME)
        )
        assertNull(QueryCallerIdentity.resolve(principal(name = "  "), CallerIdentityPart.USER_NAME))
    }

    // S3 / R3: spoof stripping

    @ParameterizedTest
    @ValueSource(strings = ["callerId", "CALLERID", "callerid", "CallerName", "CALLERNAME"])
    fun `a spoofed caller identity argument in any casing never reaches filters or the query`(key: String) = runBlocking {
        val performer = performer()
        val seenByFilter = mutableListOf<Set<String>>()
        val filter = QueryFilter {
            seenByFilter.add(it.request.arguments.keys.toSet())
            QueryResult.success<Any?>(it.correlationId)
        }
        val result = pipeline(performer, listOf(filter)).perform(
            QueryRequest(name, mapOf(key to "spoofed", "count" to 3)),
            options(principal("sub" to "authenticated-id", "preferred_username" to "pref"))
        )

        assertTrue(result.isSuccess)
        assertEquals(listOf(setOf("count")), seenByFilter)
        assertEquals(1, performer.invocations)
        assertEquals(setOf("count"), performer.lastArguments.keys)
    }

    @Test
    fun `spoofed keys are stripped under both the declared and the wire spelling`() {
        val descriptor = QueryDescriptor(
            "mine", "io.cratis.Orders", "java.lang.Object",
            parameters = listOf(
                ParameterDescriptor("caller_id", TypeShapeDescriptor.value("kotlin.String"), QueryParameterSource.CALLER_IDENTITY_ID),
                ParameterDescriptor("count", TypeShapeDescriptor.value("kotlin.Int"), QueryParameterSource.CLIENT)
            )
        )
        val stripped = QueryCallerIdentity.strip(
            descriptor, mapOf("caller_id" to "a", "CALLERID" to "b", "callerId" to "c", "Caller_ID" to "d", "count" to 1)
        )

        assertEquals(setOf("count"), stripped.keys)
    }

    @Test
    fun `a wire spelling colliding with a reserved key fails registration`() = assertRejected(
        caller("tenant_id", TypeShapeDescriptor.value("kotlin.String")), "tenant_id"
    )

    @Test
    fun `the query receives the identity of the authenticated caller`() = runBlocking {
        val performer = performer()
        pipeline(performer).perform(
            QueryRequest(name, mapOf("CALLERID" to "spoofed-id", "count" to 3)),
            options(principal("sub" to "authenticated-id", "preferred_username" to "pref"))
        )

        assertEquals("authenticated-id", performer.lastId)
        assertEquals("pref", performer.lastUserName)
    }

    @Test
    fun `an authorization filter refuses an unresolvable caller before any filter runs`() = runBlocking {
        val performer = performer()
        var ordinaryFilterRan = false
        val result = pipeline(performer, listOf(QueryFilter {
            ordinaryFilterRan = true
            QueryResult.success<Any?>(it.correlationId)
        })).perform(QueryRequest(name), options(ArcPrincipal.anonymous()))

        assertFalse(result.isAuthorized)
        assertFalse(ordinaryFilterRan)
    }

    // S5: observable pipeline

    @Test
    fun `an observable query refuses an anonymous caller and strips spoofed keys for an authenticated one`() = runBlocking {
        val performer = performer().also { it.observable = true }
        val registry = ConcurrentQueryPerformerRegistry().also { it.register(performer) }
        val pipeline = DefaultObservableQueryPipeline(registry)

        val refused = pipeline.open(QueryRequest(name, mapOf("callerid" to "spoofed")), options(ArcPrincipal.anonymous()), null)
        assertTrue(refused is ObservableQueryOpenResult.Failure)
        assertFalse((refused as ObservableQueryOpenResult.Failure).result.isAuthorized)
        assertEquals(0, performer.invocations)

        val opened = pipeline.open(
            QueryRequest(name, mapOf("CallerId" to "spoofed", "count" to 2)),
            options(principal("sub" to "authenticated-id")),
            null
        )
        (opened as ObservableQueryOpenResult.Stream).results.toList()
        assertEquals("authenticated-id", performer.lastId)
        assertEquals(setOf("count"), performer.lastArguments.keys)
    }

    // S7 / L1 / L2: registration

    @Test
    fun `a valid declaration registers`() {
        ConcurrentQueryPerformerRegistry().register(performer())
    }

    @Test
    fun `a nullable string parameter fails registration naming the parameter`() = assertRejected(
        caller("callerId", TypeShapeDescriptor.value("kotlin.String", nullable = true)), "callerId"
    )

    @Test
    fun `a non string parameter fails registration naming the parameter`() = assertRejected(
        caller("callerId", TypeShapeDescriptor.value("kotlin.Int")), "callerId"
    )

    @Test
    fun `a collection parameter fails registration naming the parameter`() = assertRejected(
        caller("callerId", TypeShapeDescriptor.sequence(SequenceKind.LIST, TypeShapeDescriptor.value("kotlin.String"))), "callerId"
    )

    @ParameterizedTest
    @ValueSource(strings = ["page", "PageSize", "sortBy", "SORTDIRECTION", "waitForFirstResult", "WaitForFirstResultTimeout", "tenantId", "TENANTID", "X-Cratis-Rehearsal", "x-cratis-branch", "paging", "Sorting", "_cratisUiCulture", "UI-Culture", "X-Allowed-Severity", "x-cratis-tenant-id"])
    fun `a name colliding with a key the host reads fails registration regardless of casing`(reserved: String) =
        assertRejected(caller(reserved, TypeShapeDescriptor.value("kotlin.String")), reserved)

    @Test
    fun `a name the host is configured to read fails registration regardless of casing`() {
        val failure = assertThrows(InvalidCallerIdentityParameterException::class.java) {
            ConcurrentQueryPerformerRegistry(listOf("Tenant_Key")).register(
                performer(listOf(caller("tenant_KEY", TypeShapeDescriptor.value("kotlin.String"))))
            )
        }
        assertEquals("tenant_KEY", failure.parameterName)
    }

    @Test
    fun `two caller identity parameters of the same name fail registration`() = assertRejected(
        listOf(
            caller("callerId", TypeShapeDescriptor.value("kotlin.String")),
            ParameterDescriptor("CallerID", TypeShapeDescriptor.value("kotlin.String"), QueryParameterSource.CALLER_IDENTITY_USER_NAME)
        ),
        "callerId"
    )

    @Test
    fun `an ordinary parameter named like a caller identity parameter fails registration even when it is declared first`() =
        assertRejected(
            listOf(
                ParameterDescriptor("CALLERID", TypeShapeDescriptor.value("kotlin.String"), QueryParameterSource.CLIENT),
                caller("callerId", TypeShapeDescriptor.value("kotlin.String"))
            ),
            "callerId"
        )

    @Test
    fun `a name colliding case insensitively with another parameter fails registration`() = assertRejected(
        listOf(
            caller("callerId", TypeShapeDescriptor.value("kotlin.String")),
            ParameterDescriptor("CALLERID", TypeShapeDescriptor.value("kotlin.String"), QueryParameterSource.CLIENT)
        ),
        "callerId"
    )

    @Test
    fun `a wire alias of another parameter fails registration`() = assertRejected(
        listOf(
            ParameterDescriptor("caller_id", TypeShapeDescriptor.value("kotlin.String"), QueryParameterSource.CLIENT),
            caller("callerId", TypeShapeDescriptor.value("kotlin.String"))
        ),
        "callerId"
    )

    @Test
    fun `the same descriptor instance repeated in the parameter list fails registration`() {
        val repeated = caller("callerId", TypeShapeDescriptor.value("kotlin.String"))

        assertRejected(listOf(repeated, repeated), "callerId")
    }

    @Test
    fun `a rejected declaration is not registered`() {
        val registry = ConcurrentQueryPerformerRegistry()
        assertThrows(InvalidCallerIdentityParameterException::class.java) {
            registry.register(performer(listOf(caller("callerId", TypeShapeDescriptor.value("kotlin.Int")))))
        }
        assertTrue(registry.snapshot().isEmpty())
    }

    private fun assertRejected(parameter: ParameterDescriptor, expectedName: String) =
        assertRejected(listOf(parameter), expectedName)

    private fun assertRejected(parameters: List<ParameterDescriptor>, expectedName: String) {
        val failure = assertThrows(InvalidCallerIdentityParameterException::class.java) {
            ConcurrentQueryPerformerRegistry().register(performer(parameters))
        }
        assertEquals(expectedName, failure.parameterName)
        assertTrue(failure.message!!.contains(expectedName))
    }

    private fun caller(parameterName: String, shape: TypeShapeDescriptor) =
        ParameterDescriptor(parameterName, shape, QueryParameterSource.CALLER_IDENTITY_ID)

    private fun performer(parameters: List<ParameterDescriptor>? = null) = CallerPerformer(
        name,
        parameters ?: listOf(
            ParameterDescriptor("count", TypeShapeDescriptor.value("kotlin.Int"), QueryParameterSource.CLIENT),
            ParameterDescriptor("callerId", TypeShapeDescriptor.value("kotlin.String"), QueryParameterSource.CALLER_IDENTITY_ID),
            ParameterDescriptor("callerName", TypeShapeDescriptor.value("kotlin.String"), QueryParameterSource.CALLER_IDENTITY_USER_NAME)
        )
    )

    private fun pipeline(performer: QueryPerformer, filters: List<QueryFilter> = emptyList()): DefaultQueryPipeline {
        val registry = ConcurrentQueryPerformerRegistry()
        registry.register(performer)
        return DefaultQueryPipeline(registry, filters)
    }

    private class CallerPerformer(
        override val fullyQualifiedName: FullyQualifiedQueryName,
        parameters: List<ParameterDescriptor>
    ) : QueryPerformer {
        override var descriptor = QueryDescriptor("mine", "io.cratis.Orders", "java.lang.Object", parameters = parameters)
        var observable = false
            set(value) {
                field = value
                descriptor = QueryDescriptor(
                    "mine", "io.cratis.Orders", "java.lang.Object", parameters = descriptor.parameters,
                    transport = if (value) QueryTransportType.OBSERVABLE else QueryTransportType.REQUEST_RESPONSE
                )
            }
        override val allowsAnonymous = true
        override val supportsPaging = false
        var invocations = 0
        var lastId: String? = null
        var lastUserName: String? = null
        var lastArguments: Map<String, Any?> = emptyMap()

        override suspend fun perform(context: QueryContext): Any? {
            invocations++
            lastArguments = context.request.arguments
            lastId = QueryCallerIdentity.resolveOrThrow(context, "callerId", CallerIdentityPart.ID)
            lastUserName = QueryCallerIdentity.resolveOrThrow(context, "callerName", CallerIdentityPart.USER_NAME)
            return if (observable) flowOf(listOf(lastId)) else listOf(lastId)
        }
    }
}
