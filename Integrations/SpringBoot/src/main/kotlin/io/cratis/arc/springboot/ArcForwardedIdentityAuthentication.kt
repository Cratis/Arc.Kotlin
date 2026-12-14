// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.authorization.ArcPrincipal
import org.springframework.security.authentication.AbstractAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority

/**
 * The Spring Security authentication of a request whose AuthProxy forwarded identity verified. Its principal is the Arc
 * principal; its name the principal's name; its authorities the principal's roles prefixed with `ROLE_`.
 */
public class ArcForwardedIdentityAuthentication(
    /** The verified Arc principal. */
    public val arcPrincipal: ArcPrincipal
) : AbstractAuthenticationToken(arcPrincipal.roles.map { SimpleGrantedAuthority("ROLE_$it") }) {
    init {
        isAuthenticated = arcPrincipal.isAuthenticated
    }

    override fun getCredentials(): Any? = null

    override fun getPrincipal(): Any = arcPrincipal

    override fun getName(): String = arcPrincipal.name ?: arcPrincipal.id
}
