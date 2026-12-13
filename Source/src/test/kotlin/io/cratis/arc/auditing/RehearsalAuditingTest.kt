// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.auditing

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.rehearsals.RehearsalContext
import io.cratis.arc.rehearsals.RehearsalRefusal
import io.cratis.arc.rehearsals.RehearsalTrust
import io.cratis.arc.rehearsals.SelectableRehearsals
import io.cratis.arc.rehearsals.SelectionPurpose
import io.cratis.arc.rehearsals.rehearsal
import io.cratis.arc.switching.AvailabilityOverridePermission
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RehearsalAuditingTest {
    private val records = mutableListOf<AuditRecord>()
    private val tags = mutableListOf<Triple<String?, String?, Boolean>>()
    private val telemetry = object : AuditTelemetry {
        override fun tagRequest(tenant: String?, rehearsal: String?, elevated: Boolean) {
            tags += Triple(tenant, rehearsal, elevated)
        }
        override fun recorded(record: AuditRecord) = Unit
    }
    private val auditing = RehearsalAuditing(Audit(records::add), telemetry)
    private val ada = ArcPrincipal("ada", true, id = "ada-id")
    private val staging = rehearsal("Staging")
    private val selectable = SelectableRehearsals(listOf("Staging"), "narrow")

    @Test
    fun `production without overrides is tagged and not audited`() {
        auditing.admitted(ada, "acme", RehearsalContext.PRODUCTION)
        assertEquals(listOf(Triple<String?, String?, Boolean>("acme", null, false)), tags)
        assertTrue(records.isEmpty())
    }

    @Test
    fun `a rehearsal accepted on a Development host or by policy is audited, one proven by AuthProxy is not`() {
        auditing.admitted(ada, "acme", RehearsalContext(staging, trust = RehearsalTrust.Development))
        auditing.admitted(ada, "acme", RehearsalContext(staging, trust = RehearsalTrust.Policy))
        auditing.admitted(ada, "acme", RehearsalContext(staging, trust = RehearsalTrust.Proof))
        assertEquals(
            listOf(
                AuditRecord(AuditAction.NonDefaultContextAccepted, "ada-id", "acme", "Staging", "Development"),
                AuditRecord(AuditAction.NonDefaultContextAccepted, "ada-id", "acme", "Staging", "Policy")
            ),
            records
        )
        assertEquals(Triple<String?, String?, Boolean>("acme", "Staging", true), tags.last())
    }

    @Test
    fun `using availability overrides is audited with the permission`() {
        auditing.admitted(ada, null, RehearsalContext(null, "v1.0123456789abcdef.AQ", AvailabilityOverridePermission.Narrow, RehearsalTrust.Proof))
        assertEquals(listOf(AuditRecord(AuditAction.AvailabilityOverridesUsed, "ada-id", null, null, "narrow")), records)
    }

    @Test
    fun `a selection is audited as confirmed or refused, and only a refused revalidation is audited`() {
        auditing.selection(ada, "acme", SelectionPurpose.Select, "staging", selectable)
        auditing.selection(ada, "acme", SelectionPurpose.Select, "Demo", selectable)
        auditing.selection(ada, "acme", SelectionPurpose.Revalidate, "Staging", selectable)
        auditing.selection(ada, "acme", SelectionPurpose.Revalidate, "Demo", selectable)
        auditing.selection(ada, "acme", SelectionPurpose.Select, null, selectable)
        assertEquals(
            listOf(AuditAction.RehearsalSelectionConfirmed, AuditAction.RehearsalSelectionRefused, AuditAction.RehearsalRevalidationRefused),
            records.map(AuditRecord::action)
        )
        assertEquals(listOf(null, "forbidden", "forbidden"), records.map(AuditRecord::refusal))
    }

    @Test
    fun `a refusal carries why, and a refused request is audited only for an authenticated caller naming a valid rehearsal`() {
        auditing.selection(ada, "acme", SelectionPurpose.Select, "Demo", SelectableRehearsals(emptyList(), "none", "not-available"))
        auditing.refused(ada, "acme", "Staging", RehearsalRefusal.NotAvailable)
        auditing.refused(ArcPrincipal.anonymous(), "acme", "Staging", RehearsalRefusal.NotPermitted)
        auditing.refused(ada, "acme", "not valid", RehearsalRefusal.Malformed)
        assertEquals(
            listOf(
                AuditRecord(AuditAction.RehearsalSelectionRefused, "ada-id", "acme", "Demo", "none", "not-available"),
                AuditRecord(AuditAction.RehearsalSelectionRefused, "ada-id", "acme", "Staging", refusal = "not-available")
            ),
            records
        )
    }

    @Test
    fun `an invalid rehearsal name never enters the audit trail`() {
        auditing.selection(ada, "acme", SelectionPurpose.Select, "not\nvalid", selectable)
        assertEquals(AuditAction.RehearsalSelectionRefused, records.single().action)
        assertNull(records.single().rehearsal)
    }

    @Test
    fun `a failing audit never fails the request`() {
        val failing = RehearsalAuditing(Audit { throw IllegalStateException("down") })
        failing.admitted(ada, "acme", RehearsalContext(staging, trust = RehearsalTrust.Policy))
        failing.selection(ada, "acme", SelectionPurpose.Select, "Staging", selectable)
    }

    @Test
    fun `the event identifiers are stable`() {
        assertEquals((9100..9107).toList(), AuditAction.entries.map(AuditAction::eventId))
    }
}
