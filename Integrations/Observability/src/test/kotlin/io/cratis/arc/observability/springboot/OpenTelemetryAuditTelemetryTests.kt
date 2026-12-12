// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.observability.springboot

import io.cratis.arc.auditing.AuditAction
import io.cratis.arc.auditing.AuditRecord
import io.cratis.arc.auditing.AuditTelemetry
import io.micrometer.observation.ObservationRegistry
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanContext
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.api.trace.TraceFlags
import io.opentelemetry.api.trace.TraceState
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner

class OpenTelemetryAuditTelemetryTests {
    private class RecordingSpan : Span {
        val attributes = LinkedHashMap<String, Any?>()
        val events = ArrayList<Pair<String, Attributes>>()
        private val context = SpanContext.create("0123456789abcdef0123456789abcdef", "0123456789abcdef", TraceFlags.getSampled(), TraceState.getDefault())

        override fun <T : Any> setAttribute(key: AttributeKey<T>, value: T?): Span = apply { attributes[key.key] = value }
        override fun addEvent(name: String, attributes: Attributes): Span = apply { events += name to attributes }
        override fun addEvent(name: String, attributes: Attributes, timestamp: Long, unit: TimeUnit): Span = addEvent(name, attributes)
        override fun setStatus(statusCode: StatusCode, description: String): Span = this
        override fun recordException(exception: Throwable, additionalAttributes: Attributes): Span = this
        override fun updateName(name: String): Span = this
        override fun end() = Unit
        override fun end(timestamp: Long, unit: TimeUnit) = Unit
        override fun getSpanContext(): SpanContext = context
        override fun isRecording(): Boolean = true
    }

    @Test
    fun `the request span is tagged with the tenant, the rehearsal and whether it is elevated`() {
        val span = RecordingSpan()
        span.makeCurrent().use { OpenTelemetryAuditTelemetry().tagRequest("acme", "Staging", true) }
        assertEquals(mapOf("cratis.tenant" to "acme", "cratis.rehearsal" to "Staging", "cratis.selection.elevated" to true), span.attributes)
    }

    @Test
    fun `an audited action becomes an event of the current span`() {
        val span = RecordingSpan()
        span.makeCurrent().use {
            OpenTelemetryAuditTelemetry().recorded(AuditRecord(AuditAction.RehearsalSelectionConfirmed, "ada", "acme", "Staging", "narrow"))
        }
        val (name, attributes) = span.events.single()
        assertEquals("cratis.audit", name)
        assertEquals("RehearsalSelectionConfirmed", attributes.get(AttributeKey.stringKey("cratis.audit.action")))
        assertEquals("Staging", attributes.get(AttributeKey.stringKey("cratis.rehearsal")))
    }

    @Test
    fun `auto configuration contributes the telemetry when OpenTelemetry is present`() {
        ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ArcObservabilityAutoConfiguration::class.java))
            .withBean(ObservationRegistry::class.java, { ObservationRegistry.create() })
            .run { context ->
                assertThat(context.getBean(AuditTelemetry::class.java)).isInstanceOf(OpenTelemetryAuditTelemetry::class.java)
            }
    }
}
