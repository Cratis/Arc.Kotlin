// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.queries

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.metadata.ParameterDescriptor
import io.cratis.arc.metadata.QueryDescriptor
import io.cratis.arc.metadata.QueryParameterSource
import io.cratis.arc.metadata.TypeShapeKind
import io.cratis.fundamentals.strings.toCamelCase
import java.util.Locale

/**
 * The single trust-boundary implementation of caller-identity query parameters, shared by every pipeline and transport.
 *
 * The identity is read only from the authenticated principal; request values under the parameter's name are discarded.
 */
public object QueryCallerIdentity {
    private const val SUBJECT_CLAIM = "sub"
    private const val USER_NAME_CLAIM = "preferred_username"
    private const val STRING_TYPE = "kotlin.String"

    /** Request keys the host itself reads, which a caller-identity parameter must not collide with (compared case-insensitively). */
    @JvmField
    public val HOST_REQUEST_KEYS: Set<String> = setOf(
        // paging and sorting
        "page", "pagesize", "sortby", "sortdirection", "paging", "sorting",
        // wait-for-first
        "waitforfirstresult", "waitforfirstresulttimeout",
        // tenant (the default query key and header; hosts add their configured ones)
        "tenantid", "x-cratis-tenant-id",
        // localization and culture
        "_cratisuiculture", "ui-culture", "uilanguage", "accept-language",
        // rehearsal, availability overrides and forwarded identity
        "rehearsal", "purpose", "x-cratis-rehearsal", "x-cratis-expected-rehearsal", "x-cratis-branch",
        "x-cratis-availability-overrides", "x-cratis-availability-override-permission",
        "x-cratis-forwarded-identity-signature", "x-cratis-on-behalf-actor", "x-cratis-on-behalf-assertion",
        // caller-supplied severity and correlation
        "x-allowed-severity", "x-correlation-id"
    )

    /** The identity part a parameter [source] stands for, or `null` when it is not a caller-identity source. */
    @JvmStatic
    public fun partOf(source: QueryParameterSource): CallerIdentityPart? = when (source) {
        QueryParameterSource.CALLER_IDENTITY_ID -> CallerIdentityPart.ID
        QueryParameterSource.CALLER_IDENTITY_USER_NAME -> CallerIdentityPart.USER_NAME
        else -> null
    }

    /** The parameter source representing [part]. */
    @JvmStatic
    public fun sourceOf(part: CallerIdentityPart): QueryParameterSource = when (part) {
        CallerIdentityPart.ID -> QueryParameterSource.CALLER_IDENTITY_ID
        CallerIdentityPart.USER_NAME -> QueryParameterSource.CALLER_IDENTITY_USER_NAME
    }

    /** The caller-identity parameters declared by [descriptor]. */
    @JvmStatic
    public fun parameters(descriptor: QueryDescriptor): List<ParameterDescriptor> =
        descriptor.parameters.filter { partOf(it.source) != null }

    /** Whether [descriptor] declares at least one caller-identity parameter. */
    @JvmStatic
    public fun isDeclaredBy(descriptor: QueryDescriptor): Boolean = descriptor.parameters.any { partOf(it.source) != null }

    /** Whether [name] equals, case-insensitively, a caller-identity parameter of [descriptor]. */
    @JvmStatic
    public fun isCallerIdentityKey(descriptor: QueryDescriptor, name: String): Boolean =
        descriptor.parameters.any { partOf(it.source) != null && spellings(it.name).contains(fold(name)) }

    /** The declared and wire (camel-case) spellings of [name], case-folded. */
    private fun spellings(name: String): Set<String> = setOf(fold(name), fold(name.toCamelCase()), fold(name).filterNot { it == '_' || it == '-' })

    /**
     * Whether [first] and [second] can be the same request key under any declared or wire spelling (`caller_id` and
     * `callerId` overlap). The single spelling rule shared by reflection and code generation registration checks.
     */
    @JvmStatic
    public fun spellingsOverlap(first: String, second: String): Boolean = spellings(first).any { it in spellings(second) }

    /** Whether any spelling of [name] equals any spelling of a request key the host reads, or of one of [reservedRequestKeys]. */
    @JvmStatic
    @JvmOverloads
    public fun collidesWithHostKey(name: String, reservedRequestKeys: Collection<String> = emptyList()): Boolean =
        (HOST_REQUEST_KEYS + reservedRequestKeys).any { spellingsOverlap(name, it) }

    private fun fold(name: String): String = name.lowercase(Locale.ROOT)

    /** Returns [arguments] without any key that matches a caller-identity parameter of [descriptor], case-insensitively. */
    @JvmStatic
    public fun strip(descriptor: QueryDescriptor, arguments: Map<String, Any?>): Map<String, Any?> {
        if (!isDeclaredBy(descriptor) || arguments.keys.none { isCallerIdentityKey(descriptor, it) }) return arguments
        return arguments.filterKeys { !isCallerIdentityKey(descriptor, it) }
    }

    /** Returns [request] with caller-identity keys removed from its arguments; the same instance when there is nothing to remove. */
    @JvmStatic
    public fun strip(descriptor: QueryDescriptor, request: QueryRequest): QueryRequest {
        val stripped = strip(descriptor, request.arguments)
        return if (stripped === request.arguments) request else {
            QueryRequest(request.queryName, stripped, request.paging, request.sorting)
        }
    }

    /**
     * Resolves the identity [part] from [principal]: it must be authenticated. The value is returned exactly as the
     * principal carries it (trimming would merge distinct subjects); it is only trimmed to decide that it is blank. `ID` is the `sub` claim only and never [ArcPrincipal.id].
     */
    @JvmStatic
    public fun resolve(principal: ArcPrincipal, part: CallerIdentityPart): String? {
        if (!principal.isAuthenticated) return null
        val value = when (part) {
            CallerIdentityPart.ID -> claim(principal, SUBJECT_CLAIM)
            CallerIdentityPart.USER_NAME -> claim(principal, USER_NAME_CLAIM) ?: principal.name?.takeIf { it.isNotBlank() }
        }
        return value
    }

    /** Whether every caller-identity parameter of [descriptor] resolves for [principal]; `true` when it declares none. */
    @JvmStatic
    public fun canResolve(descriptor: QueryDescriptor, principal: ArcPrincipal): Boolean =
        parameters(descriptor).all { resolve(principal, partOf(it.source)!!) != null }

    /** Resolves the identity [part] for the generated performer, raising an unauthorized failure when it is unavailable. */
    @JvmStatic
    public fun resolveOrThrow(context: QueryContext, parameterName: String, part: CallerIdentityPart): String =
        resolve(context.principal, part) ?: throw CallerIdentityUnavailableException(parameterName)

    /**
     * Fails registration, naming the parameter, unless every caller-identity parameter of [descriptor] is valid: a plain
     * non-null `String`, named differently (case-insensitively) from every request key the host reads and from every other
     * parameter, so a duplicate or an ordinary parameter of the same name can never reach the request value.
     */
    @JvmStatic
    @JvmOverloads
    public fun validate(descriptor: QueryDescriptor, reservedRequestKeys: Collection<String> = emptyList()) {
        val queryName = descriptor.fullyQualifiedName
        descriptor.parameters.forEachIndexed { index, parameter ->
            if (partOf(parameter.source) == null) return@forEachIndexed
            val shape = parameter.shape
            val isPlainString = shape.kind == TypeShapeKind.VALUE && !shape.nullable && shape.typeName == STRING_TYPE
            if (!isPlainString) {
                throw InvalidCallerIdentityParameterException(queryName, parameter.name, "it must be a non-null kotlin.String.")
            }
            if (collidesWithHostKey(parameter.name, reservedRequestKeys)) {
                throw InvalidCallerIdentityParameterException(
                    queryName, parameter.name, "its name collides with a request key the host reads."
                )
            }
            if (descriptor.parameters.withIndex().any { (other, candidate) -> other != index && spellingsOverlap(candidate.name, parameter.name) }) {
                throw InvalidCallerIdentityParameterException(
                    queryName, parameter.name, "its name collides with another parameter of the query."
                )
            }
        }
    }

    private fun claim(principal: ArcPrincipal, type: String): String? =
        principal.claims.firstOrNull { it.type == type }?.value?.takeIf { it.isNotBlank() }
}
