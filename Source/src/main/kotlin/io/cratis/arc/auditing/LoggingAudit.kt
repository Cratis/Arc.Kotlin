// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.auditing

import org.slf4j.LoggerFactory

/**
 * The default [Audit]: an information entry in the `audit` logging category, with the action, its stable event identifier,
 * the subject, the tenant, the rehearsal, the refusal and the detail as structured key-value pairs; and the record handed to [telemetry].
 */
public class LoggingAudit @JvmOverloads constructor(private val telemetry: AuditTelemetry = AuditTelemetry.NONE) : Audit {
    private val logger = LoggerFactory.getLogger(AuditTelemetry.CATEGORY)

    override fun record(record: AuditRecord) {
        logger.atInfo()
            .addKeyValue("eventId", record.action.eventId)
            .addKeyValue("action", record.action.name)
            .addKeyValue("subject", record.subject)
            .addKeyValue("tenant", record.tenant)
            .addKeyValue("rehearsal", record.rehearsal)
            .addKeyValue("refusal", record.refusal)
            .addKeyValue("detail", record.detail)
            .log(MESSAGE_TEMPLATE, record.action.name, record.subject, record.tenant, record.rehearsal, record.refusal, record.detail)
        telemetry.recorded(record)
    }

    public companion object {
        /** The message of an audit entry; the same in every Arc implementation. */
        public const val MESSAGE_TEMPLATE: String = "Audit {}: subject '{}', tenant '{}', rehearsal '{}', refusal '{}', {}"
    }
}
