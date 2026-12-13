// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import java.util.Locale

/**
 * The headers of the AuthProxy signed forwarded identity v2: the signature header and every header it covers.
 *
 * An application that accepts a different credential on selected endpoints, such as a raw personal access token, must
 * refuse these headers there. [includes] is true for the signature header and every covered header, compared
 * case-insensitively, including the configured tenancy header. Arc's own v2 verification uses the same definitions.
 */
public object ForwardedIdentityV2Headers {
    /** The header carrying the `v2.<kid>.<ts>.<nonce>.<sig>` envelope. */
    public const val SIGNATURE_HEADER: String = "x-cratis-forwarded-identity-signature"

    /** The prefix of the client principal headers; every header starting with it is covered. */
    public const val PRINCIPAL_HEADER_PREFIX: String = "x-ms-client-principal"

    /** The prefix of the on-behalf-of headers; every header starting with it is covered. */
    public const val ON_BEHALF_OF_HEADER_PREFIX: String = "x-cratis-on-behalf"

    /** The exact names covered by the signature, in lowercase, besides the two prefixes and the tenancy header. */
    @JvmField
    public val COVERED_HEADERS: Set<String> = linkedSetOf(
        "x-cratis-token-client-id",
        "x-cratis-token-scope",
        "x-cratis-tenant-id",
        "tenant-id",
        "x-cratis-microservice",
        "service-id",
        "x-cratis-credential-kind",
        "x-cratis-credential-id",
        "x-cratis-issuer",
        "x-cratis-subject",
        "x-cratis-idp",
        "x-cratis-auth-time",
        "x-cratis-acr",
        "x-cratis-amr",
        "x-cratis-act",
        "x-cratis-grant-id",
        "x-cratis-policy-epoch",
        "x-cratis-sender-binding",
        "x-cratis-forwarded-token-sha256"
    ).let(java.util.Collections::unmodifiableSet)

    /**
     * Whether the header [name] is the signature header or one the signature covers, given the configured
     * [tenantHeader] (if any). Names are compared case-insensitively.
     */
    @JvmStatic
    @JvmOverloads
    public fun includes(name: String, tenantHeader: String? = null): Boolean =
        name.equals(SIGNATURE_HEADER, ignoreCase = true) || isCovered(name, tenantHeader)

    internal fun isCovered(name: String, tenantHeader: String?): Boolean {
        val upper = OrdinalIgnoreCase.upper(name)
        if (upper == SIGNATURE_UPPER) return false
        return upper.startsWith(PRINCIPAL_UPPER) ||
            upper.startsWith(ON_BEHALF_OF_UPPER) ||
            COVERED_UPPER.contains(upper) ||
            (tenantHeader != null && upper == OrdinalIgnoreCase.upper(tenantHeader))
    }

    private val SIGNATURE_UPPER = OrdinalIgnoreCase.upper(SIGNATURE_HEADER)
    private val PRINCIPAL_UPPER = OrdinalIgnoreCase.upper(PRINCIPAL_HEADER_PREFIX)
    private val ON_BEHALF_OF_UPPER = OrdinalIgnoreCase.upper(ON_BEHALF_OF_HEADER_PREFIX)
    private val COVERED_UPPER = COVERED_HEADERS.map(OrdinalIgnoreCase::upper).toSet()
}

/**
 * Ordinal case-insensitive comparison as the forwarded-identity contract defines it: each UTF-16 unit is compared by its
 * simple uppercase mapping only, so a character that merely lowercases to an ASCII letter (such as the Kelvin sign) never
 * matches it.
 */
internal object OrdinalIgnoreCase {
    fun upper(value: String): String {
        val builder = StringBuilder(value.length)
        value.forEach { builder.append(Character.toUpperCase(it)) }
        return builder.toString()
    }

    fun equals(left: String, right: String): Boolean = left.length == right.length && upper(left) == upper(right)

    /** The invariant lowercase name, as the canonical frames carry it. */
    fun lower(value: String): String = value.lowercase(Locale.ROOT)
}
