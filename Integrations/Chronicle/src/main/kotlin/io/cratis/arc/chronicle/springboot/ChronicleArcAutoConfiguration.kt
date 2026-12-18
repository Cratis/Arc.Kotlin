// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle.springboot

import io.cratis.arc.chronicle.ChronicleCommandExecutionScope
import io.cratis.arc.chronicle.ChronicleCommandResponsePreflight
import io.cratis.arc.chronicle.ChronicleCommandResponseValueHandler
import io.cratis.arc.chronicle.ChronicleCommandSideEffectHandler
import io.cratis.arc.chronicle.ChronicleCommandTransaction
import io.cratis.arc.chronicle.ChronicleReadModelForCommandResolver
import io.cratis.arc.chronicle.ChronicleReadModelInterceptor
import io.cratis.arc.chronicle.ChronicleRehearsals
import io.cratis.arc.chronicle.ConcurrencyScopeStrategy
import io.cratis.arc.chronicle.OptimisticCommandConcurrencyScopeStrategy
import io.cratis.arc.chronicle.RehearsalBranches
import io.cratis.arc.chronicle.RehearsalObserverDeliveryScope
import io.cratis.arc.chronicle.RehearsalReactors
import io.cratis.arc.rehearsals.Rehearsals
import io.cratis.arc.chronicle.EventsWithConcurrencyScopesCommandResponseValueHandler
import io.cratis.arc.chronicle.EventsWithSchedulesCommandResponseValueHandler
import io.cratis.arc.chronicle.TenantEventStoreProvider
import io.cratis.arc.chronicle.TenantEventStoreResolver
import io.cratis.arc.chronicle.tenantEventStoreResolver as composeTenantEventStoreResolver
import io.cratis.arc.commands.CommandHandlerRegistry
import io.cratis.arc.commands.CommandPipeline
import io.cratis.arc.commands.CommandResponseValueHandler
import io.cratis.arc.commands.ServiceResolver
import io.cratis.arc.springboot.ArcApplicationCoroutineScope
import io.cratis.chronicle.ChronicleOptions
import io.cratis.chronicle.IEventStore
import io.cratis.chronicle.readModels.ReadModelNamingPolicy
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Bean

/** Adds Chronicle event responses to Arc when both runtimes are available. */
@AutoConfiguration(
    afterName = [
        "io.cratis.arc.springboot.ArcAutoConfiguration",
        "io.cratis.arc.springdata.mongodb.springboot.ArcSpringDataMongoAutoConfiguration",
        "io.cratis.chronicle.spring.ChronicleAutoConfiguration"
    ]
)
@ConditionalOnClass(IEventStore::class, CommandResponseValueHandler::class)
public class ChronicleArcAutoConfiguration {
    @Autowired(required = false)
    private var concurrencyScopeStrategy: ConcurrencyScopeStrategy = OptimisticCommandConcurrencyScopeStrategy

    /**
     * Compatibility factory for the historical Arc-typed signature; the bean itself is declared by
     * [arcReadModelNamingPolicyBean], which accepts any Fundamentals naming policy.
     */
    @Deprecated("Declare an io.cratis.fundamentals.serialization.NamingPolicy and let the auto-configuration create the bean.")
    @Suppress("DEPRECATION")
    public fun arcReadModelNamingPolicy(namingPolicy: io.cratis.arc.naming.NamingPolicy): ReadModelNamingPolicy =
        ReadModelNamingPolicy { readModelClass -> namingPolicy.getReadModelName(readModelClass) }

    /**
     * Names each Chronicle read model's container with the application's
     * [io.cratis.fundamentals.serialization.NamingPolicy], so a projection lands in the collection Arc
     * reads it from.
     *
     * Chronicle's Spring Boot starter gives the single [ReadModelNamingPolicy] bean to the
     * [ChronicleOptions] it builds. This bean is registered only when exactly one naming policy
     * exists — the MongoDB integration's default or an application's own — and the application has not
     * declared a [ReadModelNamingPolicy] of its own. The policy names the container only; the read model
     * identifier is unchanged. Ordering after the MongoDB auto-configuration is what lets the
     * naming policy condition see its default bean.
     */
    @Bean("arcReadModelNamingPolicy")
    @ConditionalOnSingleCandidate(io.cratis.fundamentals.serialization.NamingPolicy::class)
    @ConditionalOnMissingBean(ReadModelNamingPolicy::class)
    internal fun arcReadModelNamingPolicyBean(
        namingPolicy: io.cratis.fundamentals.serialization.NamingPolicy
    ): ReadModelNamingPolicy =
        ReadModelNamingPolicy { readModelClass -> namingPolicy.getReadModelName(readModelClass) }

    /** Resolves tenant stores from an optional provider and the default Chronicle store. */
    @Bean
    @ConditionalOnBean(IEventStore::class)
    @ConditionalOnMissingBean(TenantEventStoreResolver::class)
    public fun tenantEventStoreResolver(
        eventStore: IEventStore,
        provider: ObjectProvider<TenantEventStoreProvider>
    ): TenantEventStoreResolver = composeTenantEventStoreResolver(eventStore, provider.getIfAvailable())

    /**
     * Connects the declared rehearsals to Chronicle: work in a rehearsal appends to, and reads from, the rehearsal's event
     * store, and each rehearsal is registered with its merge setting before it is first used.
     */
    @Bean
    @ConditionalOnMissingBean(ChronicleRehearsals::class)
    public fun chronicleRehearsals(rehearsals: ObjectProvider<Rehearsals>): ChronicleRehearsals =
        ChronicleRehearsals(rehearsals.getIfAvailable { Rehearsals.NONE })

    /**
     * The branches of the current tenant's production namespace, started from the rehearsal the work runs in; inject it as
     * `IBranches` or [RehearsalBranches] to start, get and enter branches.
     */
    @Bean
    @ConditionalOnBean(TenantEventStoreResolver::class)
    @ConditionalOnMissingBean(RehearsalBranches::class)
    public fun rehearsalBranches(
        eventStoreResolver: TenantEventStoreResolver,
        rehearsals: ChronicleRehearsals
    ): RehearsalBranches = RehearsalBranches(eventStoreResolver, rehearsals)

    /**
     * Runs every reactor and reducer delivery in the rehearsal of the namespace its events come from. Chronicle's Spring
     * Boot starter registers it with the client options; an application that builds its own `ChronicleOptions` passes it
     * to `withObserverDeliveryScopes`.
     */
    @Bean
    @ConditionalOnMissingBean(RehearsalObserverDeliveryScope::class)
    public fun rehearsalObserverDeliveryScope(rehearsals: ChronicleRehearsals): RehearsalObserverDeliveryScope =
        RehearsalObserverDeliveryScope(rehearsals)

    /** Runs reactor work in the rehearsal of the event it handles. */
    @Bean
    @ConditionalOnMissingBean(RehearsalReactors::class)
    public fun rehearsalReactors(rehearsals: ChronicleRehearsals): RehearsalReactors = RehearsalReactors(rehearsals)

    /** Holds explicit per-command Chronicle units of work without thread-local state. */
    @Bean
    @ConditionalOnBean(TenantEventStoreResolver::class)
    @ConditionalOnMissingBean(ChronicleCommandTransaction::class)
    public fun chronicleCommandTransaction(): ChronicleCommandTransaction = ChronicleCommandTransaction()

    /** Commits successful command units of work and rolls failed commands back. */
    @Bean
    @ConditionalOnBean(ChronicleCommandTransaction::class)
    @ConditionalOnMissingBean(ChronicleCommandExecutionScope::class)
    public fun chronicleCommandExecutionScope(
        transactions: ChronicleCommandTransaction
    ): ChronicleCommandExecutionScope = ChronicleCommandExecutionScope(transactions)

    /** Refuses idempotency keys in any Chronicle event returned by a command. */
    @Bean("chronicleCommandResponsePreflight")
    @ConditionalOnBean(TenantEventStoreResolver::class, CommandHandlerRegistry::class)
    @ConditionalOnMissingBean(ChronicleCommandResponsePreflight::class)
    internal fun chronicleCommandResponsePreflight(): ChronicleCommandResponsePreflight = ChronicleCommandResponsePreflight()

    /** Appends event values returned by commands and backs off for application-provided behavior. */
    @Bean
    @ConditionalOnBean(TenantEventStoreResolver::class, CommandHandlerRegistry::class)
    @ConditionalOnMissingBean(ChronicleCommandResponseValueHandler::class)
    public fun chronicleCommandResponseValueHandler(
        eventStoreResolver: TenantEventStoreResolver,
        commandHandlers: CommandHandlerRegistry,
        transactions: ChronicleCommandTransaction,
        rehearsals: ChronicleRehearsals
    ): ChronicleCommandResponseValueHandler =
        ChronicleCommandResponseValueHandler(eventStoreResolver, commandHandlers, transactions, rehearsals, concurrencyScopeStrategy)

    /** Handles cross-source event batches carrying exact concurrency scopes. */
    @Bean
    @ConditionalOnBean(TenantEventStoreResolver::class, ChronicleCommandTransaction::class)
    @ConditionalOnMissingBean(EventsWithConcurrencyScopesCommandResponseValueHandler::class)
    public fun eventsWithConcurrencyScopesCommandResponseValueHandler(
        eventStoreResolver: TenantEventStoreResolver,
        transactions: ChronicleCommandTransaction,
        rehearsals: ChronicleRehearsals
    ): EventsWithConcurrencyScopesCommandResponseValueHandler =
        EventsWithConcurrencyScopesCommandResponseValueHandler(eventStoreResolver, transactions, rehearsals)

    /** Handles events to append now together with events to append when they are due, committed in one transaction. */
    @Bean
    @ConditionalOnBean(TenantEventStoreResolver::class, ChronicleCommandTransaction::class)
    @ConditionalOnMissingBean(EventsWithSchedulesCommandResponseValueHandler::class)
    public fun eventsWithSchedulesCommandResponseValueHandler(
        eventStoreResolver: TenantEventStoreResolver,
        transactions: ChronicleCommandTransaction,
        rehearsals: ChronicleRehearsals
    ): EventsWithSchedulesCommandResponseValueHandler =
        EventsWithSchedulesCommandResponseValueHandler(eventStoreResolver, transactions, rehearsals, concurrencyScopeStrategy)

    /** Resolves Chronicle-discovered read models for command parameters with declared ownership. */
    @Bean
    @ConditionalOnBean(ChronicleOptions::class, TenantEventStoreResolver::class, ArcApplicationCoroutineScope::class)
    @ConditionalOnMissingBean(ChronicleReadModelForCommandResolver::class)
    public fun chronicleReadModelForCommandResolver(
        options: ChronicleOptions,
        eventStoreResolver: TenantEventStoreResolver,
        coroutineScope: ArcApplicationCoroutineScope,
        rehearsals: ChronicleRehearsals
    ): ChronicleReadModelForCommandResolver = ChronicleReadModelForCommandResolver(
        options.artifacts.readModels.map { it.java },
        eventStoreResolver,
        coroutineScope,
        io.cratis.arc.queries.ReadModelForCommandOwnership.DECLARED,
        rehearsals
    )

    /** Releases compliance-protected values for Chronicle-discovered query read models. */
    @Bean
    @ConditionalOnBean(ChronicleOptions::class, TenantEventStoreResolver::class, ArcApplicationCoroutineScope::class)
    @ConditionalOnMissingBean(ChronicleReadModelInterceptor::class)
    public fun chronicleReadModelInterceptor(
        options: ChronicleOptions,
        eventStoreResolver: TenantEventStoreResolver,
        coroutineScope: ArcApplicationCoroutineScope,
        rehearsals: ChronicleRehearsals
    ): ChronicleReadModelInterceptor = ChronicleReadModelInterceptor(
        options.artifacts.readModels.map { it.java },
        eventStoreResolver,
        coroutineScope,
        rehearsals
    )

    /** Executes explicitly handed-off reactor command side effects without ambient privilege. */
    @Bean
    @ConditionalOnBean(
        CommandPipeline::class,
        CommandHandlerRegistry::class,
        ServiceResolver::class,
        ArcApplicationCoroutineScope::class
    )
    @ConditionalOnMissingBean(ChronicleCommandSideEffectHandler::class)
    public fun chronicleCommandSideEffectHandler(
        pipeline: CommandPipeline,
        commandHandlers: CommandHandlerRegistry,
        serviceResolver: ServiceResolver,
        coroutineScope: ArcApplicationCoroutineScope,
        rehearsals: ChronicleRehearsals
    ): ChronicleCommandSideEffectHandler = ChronicleCommandSideEffectHandler(
        pipeline,
        commandHandlers,
        serviceResolver,
        coroutineScope,
        rehearsals
    )
}
