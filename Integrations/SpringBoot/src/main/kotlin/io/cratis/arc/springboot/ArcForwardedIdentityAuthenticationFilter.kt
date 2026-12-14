// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.authorization.ArcPrincipal
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.authentication.AbstractAuthenticationToken
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository
import org.springframework.web.filter.OncePerRequestFilter

/**
 * Installs the verified AuthProxy forwarded identity into a Spring Security chain, the counterpart of the authentication
 * handler Arc on .NET registers with ASP.NET Core. Add it to each chain that accepts forwarded identity, after existing
 * authentication mechanisms and before `AnonymousAuthenticationFilter`:
 *
 * ```kotlin
 * http.addFilterBefore(forwardedIdentity, AnonymousAuthenticationFilter::class.java)
 * ```
 *
 * The request is verified once, whether this filter or Arc's servlet filter sees it first, so a nonce is never reserved
 * twice. A verified identity becomes an authenticated [ArcForwardedIdentityAuthentication] whose authorities are the
 * principal's roles prefixed with `ROLE_`; it never replaces an identity an earlier mechanism already authenticated. A
 * request whose forwarded identity does not verify stays unauthenticated, so the chain's authorization rules refuse it.
 * The context is saved only in request attributes for asynchronous redispatch, never in the HTTP session.
 */
public class ArcForwardedIdentityAuthenticationFilter internal constructor(
    private val establish: (HttpServletRequest) -> ArcPrincipal?
) : OncePerRequestFilter() {
    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, filterChain: FilterChain) {
        val principal = establish(request)
        val previous = SecurityContextHolder.getContext()
        val existing = previous.authentication
        val install = principal != null && principal.isAuthenticated &&
            (existing == null || !existing.isAuthenticated || existing is AnonymousAuthenticationToken)
        if (install) {
            val context = SecurityContextHolder.createEmptyContext().also { it.authentication = ArcForwardedIdentityAuthentication(principal) }
            SecurityContextHolder.setContext(context)
            RequestAttributeSecurityContextRepository().saveContext(context, request, response)
        }
        try {
            filterChain.doFilter(request, response)
        } finally {
            if (install) SecurityContextHolder.setContext(previous)
        }
    }
}
