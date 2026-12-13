// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.switching

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.authorization.AuthorizationPolicyRegistry
import io.cratis.arc.rehearsals.RehearsalAccess
import io.cratis.arc.rehearsals.RehearsalAvailability
import io.cratis.arc.rehearsals.RehearsalContext
import io.cratis.arc.rehearsals.RehearsalDefinition
import io.cratis.arc.rehearsals.RehearsalGates
import io.cratis.arc.rehearsals.withRehearsal
import org.slf4j.LoggerFactory

/**
 * The default [SwitchingPolicy]: decides from what each rehearsal declares, availability first, then authorization.
 *
 * - On a Development host every rehearsal is selectable and overrides are `widen` for everyone.
 * - Elsewhere a rehearsal that declares neither availability nor a policy is `forbidden`, and so is an anonymous caller.
 * - The availability gates are evaluated through [availability] with the caller's production audiences; without it, a
 *   rehearsal with availability gates is available to nobody.
 * - The policy is an Arc authorization policy from [policies]; one that is not registered refuses.
 * - The gates are evaluated in production, so nothing they read sees the rehearsal being decided.
 */
public class DefaultSwitchingPolicy @JvmOverloads constructor(
    private val availability: RehearsalAvailability?,
    private val policies: AuthorizationPolicyRegistry?,
    private val isDevelopment: Boolean = false
) : SwitchingPolicy {
    override suspend fun accessTo(principal: ArcPrincipal, tenantId: String?, rehearsal: RehearsalDefinition): RehearsalAccess =
        if (isDevelopment) RehearsalAccess.Selectable else decide(principal, tenantId, rehearsal, rehearsal.access)

    override suspend fun overridePermissionFor(
        principal: ArcPrincipal,
        tenantId: String?,
        rehearsal: RehearsalDefinition
    ): AvailabilityOverridePermission {
        if (isDevelopment) return AvailabilityOverridePermission.Widen
        val overrides = rehearsal.overrides
        if (overrides.permission == AvailabilityOverridePermission.None) return AvailabilityOverridePermission.None
        return if (decide(principal, tenantId, rehearsal, overrides.gates) == RehearsalAccess.Selectable) {
            overrides.permission
        } else {
            AvailabilityOverridePermission.None
        }
    }

    private suspend fun decide(principal: ArcPrincipal, tenantId: String?, rehearsal: RehearsalDefinition, gates: RehearsalGates): RehearsalAccess {
        if (!gates.isDeclared || !principal.isAuthenticated) return RehearsalAccess.Forbidden
        return withRehearsal(RehearsalContext.PRODUCTION) {
            when {
                gates.availability.isNotEmpty() && !isAvailable(principal, tenantId, rehearsal, gates) -> RehearsalAccess.NotAvailable
                gates.policy != null && !isAuthorized(principal, rehearsal, gates.policy) -> RehearsalAccess.Forbidden
                else -> RehearsalAccess.Selectable
            }
        }
    }

    private suspend fun isAvailable(principal: ArcPrincipal, tenantId: String?, rehearsal: RehearsalDefinition, gates: RehearsalGates): Boolean {
        if (availability == null) {
            logger.warn(
                "The rehearsal '{}' is available for audiences, but the application has no availability; it is available to nobody",
                rehearsal.name.value()
            )
            return false
        }
        return availability.isAvailableTo(principal, tenantId, gates.availability)
    }

    private suspend fun isAuthorized(principal: ArcPrincipal, rehearsal: RehearsalDefinition, policyName: String): Boolean {
        val policy = policies?.find(policyName)
        if (policy == null) {
            logger.warn("The rehearsal '{}' requires the authorization policy '{}', which is not registered; it is refused", rehearsal.name.value(), policyName)
            return false
        }
        return policy.evaluate(principal).isAuthorized
    }

    private companion object {
        val logger = LoggerFactory.getLogger(DefaultSwitchingPolicy::class.java)
    }
}
