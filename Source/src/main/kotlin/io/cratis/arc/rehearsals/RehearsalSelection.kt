// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.switching.AvailabilityOverridePermission
import io.cratis.arc.switching.SwitchingOptions
import io.cratis.arc.switching.SwitchingPolicy
import io.cratis.arc.switching.requiredRehearsalRoles

/**
 * What a caller may select: the rehearsals it may run in, and how far it may override availability inside the one it asks
 * for. Outside Development the application lock [SwitchingOptions.allowRehearsalSwitching] must be open; then the
 * [SwitchingPolicy] decides each rehearsal. The deprecated [SwitchingOptions.rehearsalRoles], when set, then also require one
 * of their roles; they only narrow what the policy allows.
 *
 * AuthProxy confirms a selection against this through `GET /.cratis/rehearsals/selectable` before it writes the headers.
 */
public class RehearsalSelection @JvmOverloads constructor(
    private val rehearsals: Rehearsals,
    private val policy: SwitchingPolicy,
    private val options: SwitchingOptions,
    private val isDevelopment: Boolean = false
) {
    private val requiredRoles = options.requiredRehearsalRoles

    /** Why [principal], in the tenant [tenantId], may not select [rehearsal], or `null` when it may. */
    public suspend fun refusalFor(principal: ArcPrincipal, tenantId: String?, rehearsal: RehearsalDefinition): RehearsalRefusal? {
        if (!isDevelopment && !options.allowRehearsalSwitching) return RehearsalRefusal.SwitchingNotAllowed
        policy.accessTo(principal, tenantId, rehearsal).refusal?.let { return it }
        return if (isDevelopment || holdsAnyRole(principal, requiredRoles)) null else RehearsalRefusal.NotPermitted
    }

    /** Whether [principal] may select [rehearsal]; a closed application lock reads as `forbidden`. */
    public suspend fun accessTo(principal: ArcPrincipal, tenantId: String?, rehearsal: RehearsalDefinition): RehearsalAccess =
        when (refusalFor(principal, tenantId, rehearsal)) {
            null -> RehearsalAccess.Selectable
            RehearsalRefusal.NotAvailable -> RehearsalAccess.NotAvailable
            else -> RehearsalAccess.Forbidden
        }

    /**
     * What [principal] may select, and for the rehearsal [requested] (when given) the override permission inside it or why it
     * is refused. Without [requested], the permission is `none`: production always runs as declared.
     */
    @JvmOverloads
    public suspend fun selectableFor(principal: ArcPrincipal, tenantId: String?, requested: String? = null): SelectableRehearsals {
        val selectable = ArrayList<String>()
        val refusals = HashMap<String, RehearsalRefusal>()
        for (rehearsal in rehearsals.all) {
            val refusal = refusalFor(principal, tenantId, rehearsal)
            if (refusal == null) selectable += rehearsal.name.value() else refusals[rehearsal.name.physicalName] = refusal
        }
        val none = AvailabilityOverridePermission.None.wireName
        if (requested.isNullOrBlank()) return SelectableRehearsals(selectable, none)
        val definition = requested.takeIf(RehearsalName::isValid)?.let(rehearsals::find)
            ?: return SelectableRehearsals(selectable, none, RehearsalRefusal.Undeclared.wireName)
        refusals[definition.name.physicalName]?.let { return SelectableRehearsals(selectable, none, it.wireName) }
        return SelectableRehearsals(selectable, policy.overridePermissionFor(principal, tenantId, definition).wireName)
    }
}
