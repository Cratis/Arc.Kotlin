// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle.springboot

import io.cratis.arc.auditing.Audit
import io.cratis.arc.auditing.AuditTelemetry
import io.cratis.arc.auditing.LoggingAudit
import io.cratis.arc.chronicle.TenantEventStoreResolver
import io.cratis.arc.chronicle.auditing.ChronicleAudit
import io.cratis.arc.springboot.ArcApplicationCoroutineScope
import io.cratis.chronicle.IEventStore
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean

/**
 * Appends every audited action to the production event log of its tenant, on top of Arc's default log and span event.
 *
 * It is ordered before Arc's own auto-configuration so its `arcAudit` replaces Arc's default; an application `Audit` bean
 * replaces both. The tenant store resolver is looked up when an action is recorded, since it is declared later.
 */
@AutoConfiguration(
    afterName = ["io.cratis.chronicle.spring.ChronicleAutoConfiguration"],
    beforeName = ["io.cratis.arc.springboot.ArcAutoConfiguration"]
)
@ConditionalOnClass(IEventStore::class, Audit::class)
public class ChronicleArcAuditAutoConfiguration {
    /** Records audited actions in the log, the span and the production event log. */
    @Bean("arcAudit")
    @ConditionalOnBean(IEventStore::class)
    @ConditionalOnMissingBean(Audit::class)
    public fun chronicleAudit(
        eventStoreResolver: ObjectProvider<TenantEventStoreResolver>,
        coroutineScope: ArcApplicationCoroutineScope,
        telemetry: ObjectProvider<AuditTelemetry>
    ): Audit = ChronicleAudit(
        LoggingAudit(telemetry.getIfAvailable { AuditTelemetry.NONE }),
        TenantEventStoreResolver { tenant -> eventStoreResolver.ifAvailable?.resolve(tenant) },
        coroutineScope
    )
}
