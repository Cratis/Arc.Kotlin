// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

import io.cratis.arc.switching.AvailabilityOverridePermission
import io.cratis.arc.switching.SwitchingOptions
import io.cratis.arc.switching.SwitchingPolicy

/**
 * Resolves the rehearsal a request runs in, and how far it may override availability, under the trust rules:
 *
 * - A request proven to come through AuthProxy runs in what AuthProxy wrote ([RehearsalTrust.Proof]).
 * - A Development host accepts the headers as sent, with the `widen` permission ([RehearsalTrust.Development]).
 * - Behind AuthProxy ([forwardedIdentityEnabled]) nothing else is trusted: a rehearsal header without the proof is refused.
 * - Otherwise the application lock [SwitchingOptions.allowRehearsalSwitching] and the [SwitchingPolicy] decide
 *   ([RehearsalTrust.Policy]).
 *
 * A rehearsal that is not allowed is refused, never silently ignored. The [RehearsalHeaders.BRANCH] header is never read.
 */
public class RehearsalResolver(
    private val rehearsals: Rehearsals,
    private val policy: SwitchingPolicy,
    private val options: SwitchingOptions,
    private val isDevelopment: Boolean,
    private val forwardedIdentityEnabled: Boolean = false
) {
    /** Resolves [request]. */
    public fun resolve(request: RehearsalRequest): RehearsalResolution {
        val (requested, malformed) = read(request, RehearsalHeaders.REHEARSAL)
        val (sentOverrides, overridesMalformed) = read(request, RehearsalHeaders.AVAILABILITY_OVERRIDES)
        val overrides = if (overridesMalformed) null else sentOverrides
        if (malformed || (requested != null && !RehearsalName.isValid(requested))) {
            return RehearsalResolution.refused(RehearsalRefusal.Malformed, requested)
        }

        request.proof?.let { proof ->
            val permission = AvailabilityOverridePermission.fromWire(proof.availabilityOverridePermission) ?: AvailabilityOverridePermission.None
            return accept(proof.rehearsal, proof.availabilityOverrides, permission, RehearsalTrust.Proof, overridesMalformed)
        }

        if (isDevelopment) {
            return accept(requested, overrides, AvailabilityOverridePermission.Widen, RehearsalTrust.Development, overridesMalformed)
        }

        if (forwardedIdentityEnabled) {
            // Behind AuthProxy only what it proves is trusted; it strips these headers from callers.
            return if (requested == null) {
                accept(null, null, AvailabilityOverridePermission.None, RehearsalTrust.Default, overrides != null || overridesMalformed)
            } else {
                RehearsalResolution.refused(RehearsalRefusal.NotProven, requested)
            }
        }

        val permission = policy.overridePermissionFor(request.principal)
        if (requested == null) {
            return accept(null, overrides, permission, RehearsalTrust.Policy, overridesMalformed)
        }
        val rehearsal = rehearsals.find(requested) ?: return RehearsalResolution.refused(RehearsalRefusal.Undeclared, requested)
        if (!options.allowRehearsalSwitching) return RehearsalResolution.refused(RehearsalRefusal.SwitchingNotAllowed, requested)
        if (!policy.canSelectRehearsal(request.principal, rehearsal)) return RehearsalResolution.refused(RehearsalRefusal.NotPermitted, requested)
        return accept(rehearsal.name.value(), overrides, permission, RehearsalTrust.Policy, overridesMalformed)
    }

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
        // Production without overrides needs no trust, whoever decided it.
        val effectiveTrust = if (rehearsal == null && overrides == null && trust == RehearsalTrust.Policy) RehearsalTrust.Default else trust
        return RehearsalResolution.accepted(
            RehearsalContext(rehearsal, overrides, permission, effectiveTrust),
            dropped || (sentOverrides != null && !keep)
        )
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
}
