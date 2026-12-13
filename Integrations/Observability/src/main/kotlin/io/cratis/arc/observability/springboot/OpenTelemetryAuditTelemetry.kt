// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.observability.springboot

import io.cratis.arc.auditing.AuditRecord
import io.cratis.arc.auditing.AuditTelemetry
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span

/**
 * Writes the rehearsal of a request and audited actions to the current OpenTelemetry span: the attributes `cratis.tenant`,
 * `cratis.rehearsal` and `cratis.selection.elevated`, and a `cratis.audit` event per audited action.
 */
internal class OpenTelemetryAuditTelemetry : AuditTelemetry {
    override fun tagRequest(tenant: String?, rehearsal: String?, elevated: Boolean) {
        val span = Span.current()
        if (!span.spanContext.isValid) return
        tenant?.takeIf(String::isNotEmpty)?.let { span.setAttribute(AuditTelemetry.TENANT, it) }
        rehearsal?.let { span.setAttribute(AuditTelemetry.REHEARSAL, it) }
        span.setAttribute(AuditTelemetry.SELECTION_ELEVATED, elevated)
    }

    override fun recorded(record: AuditRecord) {
        val span = Span.current()
        if (!span.spanContext.isValid) return
        val attributes = Attributes.builder().put(AuditTelemetry.ACTION, record.action.name)
        record.tenant?.let { attributes.put(AuditTelemetry.TENANT, it) }
        record.rehearsal?.let { attributes.put(AuditTelemetry.REHEARSAL, it) }
        record.refusal?.let { attributes.put(AuditTelemetry.REFUSAL, it) }
        span.addEvent(AuditTelemetry.SPAN_EVENT, attributes.build())
    }
}
