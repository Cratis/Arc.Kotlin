// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

import io.cratis.arc.switching.AvailabilityOverridePermission
import io.cratis.arc.switching.SwitchingOptions
import io.cratis.arc.switching.SwitchingPolicy
import io.cratis.arc.switching.requiredRehearsalRoles

/**
 * Resolves the rehearsal a request runs in, and how far it may override availability, under the trust rules:
 *
 * - A request proven to come through AuthProxy runs in what AuthProxy wrote ([RehearsalTrust.Proof]).
 * - A Development host accepts the headers as sent, with the `widen` permission ([RehearsalTrust.Development]).
 * - Behind AuthProxy ([forwardedIdentityEnabled]) nothing else is trusted: a rehearsal header without the proof is refused.
 * - Otherwise the application lock [SwitchingOptions.allowRehearsalSwitching] and the [SwitchingPolicy] decide
 *   ([RehearsalTrust.Policy]): the rehearsal must be available to the caller and the caller must satisfy its policy. The
 *   deprecated [SwitchingOptions.rehearsalRoles], when set, then also require one of their roles.
 *   Overrides are applied only inside a rehearsal that allows them; production always runs as declared.
 *
 * A rehearsal that is not allowed is refused, never silently ignored. The [RehearsalHeaders.BRANCH] header is never read.
 */
public class RehearsalResolver @JvmOverloads constructor(
    private val rehearsals: Rehearsals,
    private val policy: SwitchingPolicy,
    private val options: SwitchingOptions,
    private val isDevelopment: Boolean,
    private val forwardedIdentityEnabled: Boolean = false
) {
    private val requiredRoles = options.requiredRehearsalRoles

    /** Resolves [request]. */
    public suspend fun resolve(request: RehearsalRequest): RehearsalResolution {
        resolveWithoutPolicy(request)?.let { return it }
        val read = read(request)
        val rehearsal = rehearsals.find(read.requested)!!
        policy.accessTo(request.principal, request.tenantId, rehearsal).refusal?.let {
            return RehearsalResolution.refused(it, read.requested)
        }
        if (!holdsAnyRole(request.principal, requiredRoles)) return RehearsalResolution.refused(RehearsalRefusal.NotPermitted, read.requested)
        val permission = policy.overridePermissionFor(request.principal, request.tenantId, rehearsal)
        return accept(rehearsal.name.value(), read.overrides, permission, RehearsalTrust.Policy, read.overridesMalformed)
    }

    /**
     * Resolves [request] when that needs no [SwitchingPolicy], so a host can admit most requests without suspending; `null`
     * when the policy has to decide, and [resolve] must be used.
     */
    public fun resolveWithoutPolicy(request: RehearsalRequest): RehearsalResolution? {
        val read = read(request)
        val requested = read.requested
        if (read.malformed || (requested != null && !RehearsalName.isValid(requested))) {
            return RehearsalResolution.refused(RehearsalRefusal.Malformed, requested)
        }
        request.proof?.let { proof ->
            val permission = AvailabilityOverridePermission.fromWire(proof.availabilityOverridePermission) ?: AvailabilityOverridePermission.None
            return accept(proof.rehearsal, proof.availabilityOverrides, permission, RehearsalTrust.Proof, read.overridesMalformed)
        }
        if (isDevelopment) {
            return accept(requested, read.overrides, AvailabilityOverridePermission.Widen, RehearsalTrust.Development, read.overridesMalformed)
        }
        val overridesSent = read.overrides != null || read.overridesMalformed
        if (forwardedIdentityEnabled) {
            // Behind AuthProxy only what its proof covers is trusted; it strips these headers from callers.
            return if (requested == null) production(overridesSent) else RehearsalResolution.refused(RehearsalRefusal.NotProven, requested)
        }
        if (requested == null) return production(overridesSent)
        rehearsals.find(requested) ?: return RehearsalResolution.refused(RehearsalRefusal.Undeclared, requested)
        if (!options.allowRehearsalSwitching) return RehearsalResolution.refused(RehearsalRefusal.SwitchingNotAllowed, requested)
        return null
    }

    private fun production(overridesDropped: Boolean): RehearsalResolution =
        accept(null, null, AvailabilityOverridePermission.None, RehearsalTrust.Default, overridesDropped)

    private fun accept(
        rehearsalName: String?,
        sentOverrides: String?,
        permission: AvailabilityOverridePermission,
        trust: RehearsalTrust,
        dropped: Boolean
    ): RehearsalResolution {
        val rehearsal = rehearsalName?.let { rehearsals.find(it) ?: return RehearsalResolution.refused(RehearsalRefusal.Undeclared, it) }
        val keep = permission != AvailabilityOverridePermission.None && sentOverrides != null
        val overrides = if (keep) sentOverrides else null
        return RehearsalResolution.accepted(
            RehearsalContext(rehearsal, overrides, permission, trust),
            dropped || (sentOverrides != null && !keep)
        )
    }

    private fun read(request: RehearsalRequest): ReadHeaders {
        val (requested, malformed) = read(request, RehearsalHeaders.REHEARSAL)
        val (overrides, overridesMalformed) = read(request, RehearsalHeaders.AVAILABILITY_OVERRIDES)
        return ReadHeaders(requested, malformed, if (overridesMalformed) null else overrides, overridesMalformed)
    }

    // One value, trimmed; an empty value is absent and more than one value is malformed.
    private fun read(request: RehearsalRequest, name: String): Pair<String?, Boolean> {
        val values = request.headerValues(name)
        return when {
            values.isEmpty() -> null to false
            values.size > 1 -> null to true
            else -> values[0].trim().takeIf(String::isNotEmpty) to false
        }
    }

    private data class ReadHeaders(val requested: String?, val malformed: Boolean, val overrides: String?, val overridesMalformed: Boolean)
}
