// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.rehearsals.ForwardedRehearsalProof
import jakarta.servlet.http.HttpServletRequest

/**
 * Verifies that a request came through AuthProxy and returns the rehearsal, overrides and override permission AuthProxy
 * wrote and its proof covers.
 *
 * With `cratis.arc.forwarded-identity.enabled`, Arc registers one that returns what a verified v3 proof covers. Without
 * one, a host with `cratis.arc.platform-identity.enabled` refuses every rehearsal header and drops every override, because
 * headers a caller wrote cannot be told from those AuthProxy wrote.
 */
public fun interface ArcRehearsalProofVerifier {
    /** The proven values, or `null` when [request] is not proven to come through AuthProxy. */
    public fun verify(request: HttpServletRequest): ForwardedRehearsalProof?
}
