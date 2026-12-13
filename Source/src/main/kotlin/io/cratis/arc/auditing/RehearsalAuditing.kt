// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.auditing

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.rehearsals.RehearsalAccess
import io.cratis.arc.rehearsals.RehearsalContext
import io.cratis.arc.rehearsals.RehearsalName
import io.cratis.arc.rehearsals.RehearsalRefusal
import io.cratis.arc.rehearsals.RehearsalTrust
import io.cratis.arc.rehearsals.SelectableRehearsals
import io.cratis.arc.rehearsals.SelectionPurpose
import io.cratis.arc.switching.AvailabilityOverridePermission
import org.slf4j.LoggerFactory

/**
 * Decides what a host audits about rehearsals, and records it through [audit]. A failure to record is logged and never
 * fails the request.
 */
public class RehearsalAuditing @JvmOverloads constructor(
    private val audit: Audit,
    private val telemetry: AuditTelemetry = AuditTelemetry.NONE
) {
    private val logger = LoggerFactory.getLogger(AuditTelemetry.CATEGORY)

    /**
     * Tags the request span with its context, and audits a rehearsal accepted directly (on a Development host or by the
     * switching policy) and the use of availability overrides.
     */
    public fun admitted(principal: ArcPrincipal, tenant: String?, context: RehearsalContext) {
        val rehearsal = context.name?.value()
        try {
            telemetry.tagRequest(tenant, rehearsal, context.isNonDefault)
        } catch (error: Exception) {
            logger.warn("The request span could not be tagged with its rehearsal", error)
        }
        if (!context.isNonDefault) return
        val subject = subjectOf(principal)
        if (context.rehearsal != null && (context.trust == RehearsalTrust.Development || context.trust == RehearsalTrust.Policy)) {
            record(AuditRecord(AuditAction.NonDefaultContextAccepted, subject, tenant, rehearsal, context.trust.name))
        }
        if (context.availabilityOverrides != null && context.overridePermission != AvailabilityOverridePermission.None) {
            record(AuditRecord(AuditAction.AvailabilityOverridesUsed, subject, tenant, rehearsal, context.overridePermission.wireName))
        }
    }

    /**
     * Audits what AuthProxy asked for through the confirmation endpoint: a confirmed or refused selection, or a refused
     * revalidation. A confirmed revalidation is not audited, and nothing is when no rehearsal was named.
     */
    public fun selection(principal: ArcPrincipal, tenant: String?, purpose: SelectionPurpose, requested: String?, selectable: SelectableRehearsals) {
        if (requested.isNullOrBlank()) return
        val confirmed = selectable.rehearsals.any { it.equals(requested, ignoreCase = true) }
        val action = when (purpose) {
            SelectionPurpose.Select -> if (confirmed) AuditAction.RehearsalSelectionConfirmed else AuditAction.RehearsalSelectionRefused
            SelectionPurpose.Revalidate -> if (confirmed) null else AuditAction.RehearsalRevalidationRefused
        } ?: return
        // Only a valid name is recorded, so a caller cannot write arbitrary text into the audit trail.
        val name = requested.takeIf(RehearsalName::isValid)
        val refusal = if (confirmed) null else selectable.refusal ?: RehearsalAccess.Forbidden.wireName
        record(AuditRecord(action, subjectOf(principal), tenant, name, selectable.overridePermission, refusal))
    }

    /**
     * Audits a request refused with 403 for the rehearsal it asked for, as a refused selection carrying the [refusal]. An
     * anonymous caller, or a header that cannot name a rehearsal, is not audited, so neither can write entries into the
     * audit trail.
     */
    public fun refused(principal: ArcPrincipal, tenant: String?, requested: String?, refusal: RehearsalRefusal) {
        if (refusal == RehearsalRefusal.Malformed || !principal.isAuthenticated) return
        val name = requested?.takeIf(RehearsalName::isValid) ?: return
        record(AuditRecord(AuditAction.RehearsalSelectionRefused, subjectOf(principal), tenant, name, refusal = refusal.wireName))
    }

    private fun record(record: AuditRecord) {
        try {
            audit.record(record)
        } catch (error: Exception) {
            logger.error("The audited action {} could not be recorded", record.action, error)
        }
    }

    private fun subjectOf(principal: ArcPrincipal): String? = if (principal.isAuthenticated) principal.id else null
}
