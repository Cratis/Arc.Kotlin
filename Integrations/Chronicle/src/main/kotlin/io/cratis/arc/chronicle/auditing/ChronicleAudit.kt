// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle.auditing

import io.cratis.arc.auditing.Audit
import io.cratis.arc.auditing.AuditAction
import io.cratis.arc.auditing.AuditRecord
import io.cratis.arc.chronicle.TenantEventStoreResolver
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory

/**
 * Records audited actions through [inner], and appends each to the production event log of its tenant as the matching
 * audit event, keyed by the subject (`anonymous` without one), as Arc on .NET does.
 *
 * Auditing never fails a request, so the append runs in [coroutineScope] after [inner] recorded the action; a failed
 * append is logged. Audit events go to production, never to a rehearsal, so merging or deleting a rehearsal cannot lose
 * them.
 */
public class ChronicleAudit(
    private val inner: Audit,
    private val eventStoreResolver: TenantEventStoreResolver,
    private val coroutineScope: CoroutineScope
) : Audit {
    private val registrations = ConcurrentHashMap<String, Deferred<Unit>>()

    override fun record(record: AuditRecord) {
        inner.record(record)
        val event = toEvent(record)
        coroutineScope.launch {
            try {
                val store = eventStoreResolver.resolve(record.tenant)?.takeIf { record.tenant == null || it.namespace == record.tenant }
                if (store == null) {
                    logger.warn("No Chronicle event store serves the tenant of the audited action {}; it was not appended", record.action.name)
                    return@launch
                }
                // Arc's audit events live outside the application's packages, so Chronicle does not discover them.
                val key = "${store.name}\n${store.namespace}"
                val registration = registrations.computeIfAbsent(key) {
                    coroutineScope.async(start = CoroutineStart.LAZY) { store.eventTypes.register(*EVENT_TYPES) }
                }
                try {
                    registration.await()
                } catch (exception: Exception) {
                    registrations.remove(key, registration)
                    throw exception
                }
                store.eventLog.append(record.subject ?: ANONYMOUS_EVENT_SOURCE, event)
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                logger.warn("The audited action {} could not be appended to Chronicle", record.action.name, exception)
            }
        }
    }

    public companion object {
        /** The event source audited actions without a subject are appended to. */
        public const val ANONYMOUS_EVENT_SOURCE: String = "anonymous"

        private val logger = LoggerFactory.getLogger(ChronicleAudit::class.java)

        private val EVENT_TYPES = arrayOf(
            RehearsalSelectionConfirmed::class,
            RehearsalSelectionRefused::class,
            RehearsalRevalidationRefused::class,
            TenantSelectionConfirmed::class,
            TenantSelectionRefused::class,
            TenantRevalidationRefused::class,
            NonDefaultContextAccepted::class,
            AvailabilityOverridesUsed::class
        )

        /** The event [record] is appended as. */
        @JvmStatic
        public fun toEvent(record: AuditRecord): Any {
            val tenant = record.tenant.orEmpty()
            val rehearsal = record.rehearsal.orEmpty()
            val detail = record.detail.orEmpty()
            val refusal = record.refusal.orEmpty()
            return when (record.action) {
                AuditAction.RehearsalSelectionConfirmed -> RehearsalSelectionConfirmed(tenant, rehearsal, detail)
                AuditAction.RehearsalSelectionRefused -> RehearsalSelectionRefused(tenant, rehearsal, detail, refusal)
                AuditAction.RehearsalRevalidationRefused -> RehearsalRevalidationRefused(tenant, rehearsal, detail, refusal)
                AuditAction.TenantSelectionConfirmed -> TenantSelectionConfirmed(tenant, rehearsal, detail)
                AuditAction.TenantSelectionRefused -> TenantSelectionRefused(tenant, rehearsal, detail)
                AuditAction.TenantRevalidationRefused -> TenantRevalidationRefused(tenant, rehearsal, detail)
                AuditAction.NonDefaultContextAccepted -> NonDefaultContextAccepted(tenant, rehearsal, detail)
                AuditAction.AvailabilityOverridesUsed -> AvailabilityOverridesUsed(tenant, rehearsal, detail)
            }
        }
    }
}
