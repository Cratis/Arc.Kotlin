// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.auditing

/**
 * Where audited actions and the context of a request also go: the span of the request, when there is one.
 *
 * Arc for Spring Boot provides an OpenTelemetry implementation when the OpenTelemetry API is on the classpath.
 */
public interface AuditTelemetry {
    /** Tags the current request span with its [tenant], [rehearsal] and whether it runs in anything else than production. */
    public fun tagRequest(tenant: String?, rehearsal: String?, elevated: Boolean)

    /** Adds [record] as an event to the current span. */
    public fun recorded(record: AuditRecord)

    public companion object {
        /** The logging category of audited actions. */
        public const val CATEGORY: String = "audit"

        /** The name of the span event of an audited action. */
        public const val SPAN_EVENT: String = "cratis.audit"

        /** The span attribute holding the tenant. */
        public const val TENANT: String = "cratis.tenant"

        /** The span attribute holding the rehearsal. */
        public const val REHEARSAL: String = "cratis.rehearsal"

        /** The span attribute telling whether the request runs in anything else than production without overrides. */
        public const val SELECTION_ELEVATED: String = "cratis.selection.elevated"

        /** The span event attribute holding the audited action. */
        public const val ACTION: String = "cratis.audit.action"

        /** The span event attribute holding why a selection or revalidation was refused. */
        public const val REFUSAL: String = "cratis.audit.refusal"

        /** Telemetry that goes nowhere. */
        @JvmStatic
        public val NONE: AuditTelemetry = object : AuditTelemetry {
            override fun tagRequest(tenant: String?, rehearsal: String?, elevated: Boolean) = Unit
            override fun recorded(record: AuditRecord) = Unit
        }
    }
}
