// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.artifacts.ArcArtifactModuleRegistry
import io.cratis.arc.availability.AvailabilityOptions
import io.cratis.arc.availability.AvailabilityService
import io.cratis.arc.availability.AvailablePartsQuery
import io.cratis.arc.availability.CommandAvailabilityFilter
import io.cratis.arc.availability.QueryAvailabilityFilter
import io.cratis.arc.authentication.AsyncAuthentication
import io.cratis.arc.authentication.AsyncAuthenticationHandler
import io.cratis.arc.authentication.AsyncClaimsTransformation
import io.cratis.arc.authentication.AsyncRolesProvider
import io.cratis.arc.authentication.Authentication
import io.cratis.arc.authentication.AuthenticationHandler
import io.cratis.arc.authentication.ClaimsTransformation
import io.cratis.arc.authentication.DefaultAuthentication
import io.cratis.arc.authentication.RolesProvider
import io.cratis.arc.authentication.asAuthenticationHandler
import io.cratis.arc.authentication.asClaimsTransformation
import io.cratis.arc.authentication.asRolesProvider
import io.cratis.arc.authorization.AuthorizationEvaluator
import io.cratis.arc.authorization.AuthorizationManifestService
import io.cratis.arc.authorization.AuthorizationPolicy
import io.cratis.arc.authorization.AuthorizationPolicyRegistry
import io.cratis.arc.authorization.ConcurrentAuthorizationPolicyRegistry
import io.cratis.arc.authorization.Role
import io.cratis.arc.commands.AsyncCommandPipeline
import io.cratis.arc.commands.CommandAuthorizationFilter
import io.cratis.arc.commands.CommandExecutionScope
import io.cratis.arc.commands.CommandFilter
import io.cratis.arc.commands.CommandHandlerRegistry
import io.cratis.arc.commands.CommandContextValuesProvider
import io.cratis.arc.commands.CommandPipeline
import io.cratis.arc.commands.CommandResponsePreflight
import io.cratis.arc.commands.CommandResponseValueHandler
import io.cratis.arc.commands.CommandValidator
import io.cratis.arc.commands.ConcurrentCommandHandlerRegistry
import io.cratis.arc.commands.DefaultCommandPipeline
import io.cratis.arc.commands.DefaultCommandValidationFilter
import io.cratis.arc.commands.ServiceResolver
import io.cratis.arc.java.BlockingCommandPipeline
import io.cratis.arc.java.BlockingQueryPipeline
import io.cratis.arc.json.ArcJacksonModule
import io.cratis.arc.introspection.DefaultIntrospectionService
import io.cratis.arc.introspection.IntrospectionService
import io.cratis.arc.polymorphism.ConcurrentDerivedTypeRegistry
import io.cratis.arc.polymorphism.DerivedTypeRegistrar
import io.cratis.arc.polymorphism.DerivedTypeRegistry
import io.cratis.arc.queries.AsyncQueryPipeline
import io.cratis.arc.queries.ConcurrentQueryPerformerRegistry
import io.cratis.arc.queries.CanResolveReadModelForCommand
import io.cratis.arc.queries.DefaultObservableQueryEmissionGuards
import io.cratis.arc.queries.DefaultObservableQueryPipeline
import io.cratis.arc.queries.DefaultQueryHealthTracker
import io.cratis.arc.queries.DefaultQueryPipeline
import io.cratis.arc.queries.DefaultQueryRenderers
import io.cratis.arc.queries.DefaultQueryValidationFilter
import io.cratis.arc.queries.DefaultReadModelInterceptors
import io.cratis.arc.queries.GuardObservableQueryEmission
import io.cratis.arc.queries.InterceptReadModel
import io.cratis.arc.queries.ObservableQueryEmissionGuards
import io.cratis.arc.queries.ObservableQueryPipeline
import io.cratis.arc.queries.QueryAuthorizationFilter
import io.cratis.arc.queries.QueryFilter
import io.cratis.arc.queries.QueryHealthTracker
import io.cratis.arc.queries.QueryPerformerRegistry
import io.cratis.arc.queries.QueryPipeline
import io.cratis.arc.queries.QueryRendererFor
import io.cratis.arc.queries.QueryRenderers
import io.cratis.arc.queries.QueryValidator
import io.cratis.arc.queries.ReadModelForCommandResolverRegistry
import io.cratis.arc.queries.ReadModelInterceptors
import io.cratis.arc.tenancy.TenantIdResolver
import io.cratis.arc.validation.ConceptValidator
import io.cratis.arc.validation.ConceptValidationExclusion
import io.cratis.arc.validation.ModelValidator
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.SmartInitializingSingleton
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Lazy
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order

/** Host-neutral Arc runtime wiring shared by web and non-web Spring Boot applications. */
@AutoConfiguration
@EnableConfigurationProperties(ArcProperties::class)
@Import(ArcJacksonObjectMapperConfiguration::class, ArcRehearsalConfiguration::class)
public class ArcAutoConfiguration {
    // Field injection preserves the published no-arg constructor and two-provider bean factory descriptor.
    // Dependency resolution retains original contributions and order metadata that adapters cannot carry.
    @Autowired
    private var authenticationApplicationContext: ApplicationContext? = null

    // An injected provider preserves candidate eligibility and factory-method ordering without changing
    // the published no-arg constructor or one-provider validation factories. Standalone calls stay typed-only.
    @Autowired
    private var conceptValidators: ObjectProvider<ConceptValidator<*>>? = null

    // Claims transformations and roles providers are optional additions to the authentication chain. Field injection
    // keeps the published two-provider arcAuthentication descriptor; direct callers simply get none.
    @Autowired
    private var claimsTransformations: ObjectProvider<ClaimsTransformation>? = null

    @Autowired
    private var asyncClaimsTransformations: ObjectProvider<AsyncClaimsTransformation>? = null

    @Autowired
    private var rolesProviders: ObjectProvider<RolesProvider>? = null

    @Autowired
    private var asyncRolesProviders: ObjectProvider<AsyncRolesProvider>? = null

    @Autowired
    private var modelValidators: ObjectProvider<ModelValidator<*>>? = null

    @Autowired
    private var validationArtifactModules: ObjectProvider<ArcArtifactModules>? = null

    private fun registeredModelValidators(): List<ModelValidator<*>> =
        ArcArtifactModuleRegistry.modelValidators(
            validationArtifactModules?.getObject()?.validationModules.orEmpty(),
            modelValidators?.orderedStream()?.toList().orEmpty()
        )

    @Autowired
    private var conceptExclusions: ObjectProvider<ConceptValidationExclusion>? = null

    // Resolve lazily at the existing factory to preserve its published descriptor and mapper authority/backoff.
    @Autowired
    private var emissionGuardMapper: ObjectProvider<tools.jackson.databind.ObjectMapper>? = null

    @Autowired
    private var responsePreflights: ObjectProvider<CommandResponsePreflight>? = null

    /**
     * Verifies that the build-time endpoint options recorded by the Arc Gradle plugin match the
     * runtime configuration. Fails startup if the resource is present and any setting disagrees;
     * does nothing when the resource is absent (no proxies were generated).
     */
    @Bean
    internal fun arcEndpointOptionsConsistency(
        properties: ArcProperties
    ): ArcEndpointOptionsConsistencyMark {
        ArcEndpointOptionsVerifier.verify(
            properties.endpoints.toOptions(),
            ArcAutoConfiguration::class.java.classLoader
        )
        return ArcEndpointOptionsConsistencyMark()
    }

    /** Resolves tenants from the configured strategy chain unless the application supplies an override. */
    @Bean
    @ConditionalOnMissingBean(TenantIdResolver::class)
    public fun arcTenantIdResolver(properties: ArcProperties): TenantIdResolver =
        configuredTenantIdResolver(properties)

    /** Enforces authenticated tenant memberships unless the application supplies an override. */
    @Bean
    @ConditionalOnMissingBean(TenantAccessEvaluator::class)
    public fun arcTenantAccessEvaluator(properties: ArcProperties): TenantAccessEvaluator =
        defaultTenantAccessEvaluator(properties)

    /** Captures and resolves tenant context once at each transport entry point. */
    @Bean
    @ConditionalOnMissingBean
    internal fun arcTenantResolutionService(
        resolver: TenantIdResolver,
        accessEvaluator: TenantAccessEvaluator,
        properties: ArcProperties
    ): ArcTenantResolutionService = ArcTenantResolutionService(resolver, accessEvaluator, properties)

    /** Registry populated from generated artifact modules. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcCommandHandlerRegistry(): CommandHandlerRegistry = ConcurrentCommandHandlerRegistry()

    /** Creates a query performer registry with default Arc properties. */
    @Deprecated(
        "Use the properties-aware factory.",
        ReplaceWith("arcQueryPerformerRegistry(ArcProperties())", "io.cratis.arc.springboot.ArcProperties")
    )
    public fun arcQueryPerformerRegistry(): QueryPerformerRegistry = arcQueryPerformerRegistry(ArcProperties())

    /** Registry populated from generated query performers. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcQueryPerformerRegistry(properties: ArcProperties): QueryPerformerRegistry = ConcurrentQueryPerformerRegistry(
        // The request keys this host is configured to read, which a caller-identity parameter must not collide with.
        listOfNotNull(
            properties.tenancy.queryParameterName,
            properties.tenancy.headerName,
            properties.tenantHeader,
            properties.correlationHeader
        )
    )

    /** Loads generated modules from both ServiceLoader and ordinary Spring beans. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcArtifactModules(
        applicationContext: ApplicationContext,
        commandHandlers: CommandHandlerRegistry,
        queryPerformers: QueryPerformerRegistry
    ): ArcArtifactModules = ArcArtifactModules(applicationContext, commandHandlers, queryPerformers)

    /**
     * Globally Spring-ordered host-neutral authentication chain; an application may replace the complete service.
     * Directly constructed configurations retain the legacy concatenation of the two supplied provider chains.
     */
    @Bean
    @ConditionalOnMissingBean(Authentication::class)
    public fun arcAuthentication(
        handlers: ObjectProvider<AuthenticationHandler>,
        asyncHandlers: ObjectProvider<AsyncAuthenticationHandler>
    ): Authentication {
        val transformations = orderedClaimsTransformations()
        val roles = orderedRolesProviders()
        val applicationContext = authenticationApplicationContext
            ?: return DefaultAuthentication(
                handlers.orderedStream().toList() + asyncHandlers.orderedStream().map { it.asAuthenticationHandler() }.toList(),
                transformations,
                roles
            )
        val contributions = AuthenticationContributions.ordered(applicationContext.autowireCapableBeanFactory as DefaultListableBeanFactory)
        return DefaultAuthentication(contributions.map { contribution ->
            when (contribution) {
                is AuthenticationHandler -> contribution
                is AsyncAuthenticationHandler -> contribution.asAuthenticationHandler()
                else -> error("Unexpected authentication contribution '${contribution.javaClass.name}'.")
            }
        }, transformations, roles)
    }

    private fun orderedClaimsTransformations(): List<ClaimsTransformation> =
        claimsTransformations?.orderedStream()?.toList().orEmpty() +
            asyncClaimsTransformations?.orderedStream()?.map { it.asClaimsTransformation() }?.toList().orEmpty()

    private fun orderedRolesProviders(): List<RolesProvider> =
        rolesProviders?.orderedStream()?.toList().orEmpty() +
            asyncRolesProviders?.orderedStream()?.map { it.asRolesProvider() }?.toList().orEmpty()

    /** Java-friendly asynchronous authentication service. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcAsyncAuthentication(
        authentication: Authentication,
        coroutineScope: ArcApplicationCoroutineScope
    ): AsyncAuthentication = AsyncAuthentication.fromCoroutineScope(authentication, coroutineScope)

    /** Deterministic registry-backed command and query metadata. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcIntrospectionService(
        commandHandlers: CommandHandlerRegistry,
        queryPerformers: QueryPerformerRegistry,
        properties: ArcProperties
    ): IntrospectionService = DefaultIntrospectionService(commandHandlers, queryPerformers, properties.endpoints.toOptions())

    /** Validates the same declared roles as the authorization manifest, before the host accepts traffic. */
    @Bean
    @Lazy(false)
    internal fun arcRoleDeclarationValidation(
        applicationContext: ApplicationContext,
        introspection: ObjectProvider<IntrospectionService>,
    ): SmartInitializingSingleton = SmartInitializingSingleton {
        val roles = applicationContext.getBeansOfType(Role::class.java).values.toList()
        if (roles.isNotEmpty()) {
            AuthorizationManifestService(introspection.getObject()) { roles }.manifest()
        }
    }

    /** Registry containing host-neutral policies keyed by their Spring bean names. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcAuthorizationPolicyRegistry(
        policies: Map<String, AuthorizationPolicy>
    ): AuthorizationPolicyRegistry = ConcurrentAuthorizationPolicyRegistry().also { registry ->
        policies.toSortedMap().forEach(registry::register)
    }

    /** Evaluates generated authorization metadata. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcAuthorizationEvaluator(policies: AuthorizationPolicyRegistry): AuthorizationEvaluator =
        AuthorizationEvaluator(policies)

    /** Resolves generated handler dependencies from Spring. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcServiceResolver(applicationContext: ApplicationContext): ServiceResolver =
        SpringServiceResolver(applicationContext)

    /**
     * Decides what is available to the caller. Present only when the application declares an [AvailabilityOptions] bean;
     * without it everything is available and nothing is decided.
     */
    @Bean
    @ConditionalOnBean(AvailabilityOptions::class)
    @ConditionalOnMissingBean
    public fun arcAvailabilityService(
        options: AvailabilityOptions,
        handlers: CommandHandlerRegistry,
        performers: QueryPerformerRegistry,
        properties: ArcProperties
    ): AvailabilityService = AvailabilityService(
        options,
        { handlers.snapshot() },
        { performers.snapshot() },
        { properties.endpoints.toOptions().segmentsToSkipForRoute }
    )

    /** Refuses a command that is not available, before authorization, validation and the handler. */
    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    @ConditionalOnBean(AvailabilityService::class)
    @ConditionalOnMissingBean
    public fun arcCommandAvailabilityFilter(service: AvailabilityService): CommandAvailabilityFilter =
        CommandAvailabilityFilter(service)

    /** Refuses a query that is not available, before authorization, validation and the performer. */
    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    @ConditionalOnBean(AvailabilityService::class)
    @ConditionalOnMissingBean
    public fun arcQueryAvailabilityFilter(service: AvailabilityService): QueryAvailabilityFilter =
        QueryAvailabilityFilter(service)

    /** The observable query behind `/.cratis/availability`, registered once artifacts are loaded. */
    @Bean
    @ConditionalOnBean(AvailabilityService::class)
    @ConditionalOnMissingBean
    public fun arcAvailablePartsQuery(service: AvailabilityService, performers: QueryPerformerRegistry): AvailablePartsQuery =
        AvailablePartsQuery(service).also(performers::register)

    /** Applies generated command authorization before all other command filters. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcCommandAuthorizationFilter(
        handlers: CommandHandlerRegistry,
        evaluator: AuthorizationEvaluator
    ): CommandAuthorizationFilter = CommandAuthorizationFilter(handlers, evaluator)

    /** Adapts Spring-ordered typed command, concept and model validator beans. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcCommandValidationFilter(
        validators: ObjectProvider<CommandValidator<*>>
    ): DefaultCommandValidationFilter = DefaultCommandValidationFilter(
        validators.orderedStream().toList(),
        conceptValidators?.orderedStream()?.toList().orEmpty(),
        registeredModelValidators(),
        conceptExclusions?.orderedStream()?.toList().orEmpty()
    )

    /** Applies generated query authorization before all other query filters. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcQueryAuthorizationFilter(
        performers: QueryPerformerRegistry,
        evaluator: AuthorizationEvaluator
    ): QueryAuthorizationFilter = QueryAuthorizationFilter(performers, evaluator)

    /** Adapts Spring-ordered query, concept and model validator beans. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcQueryValidationFilter(
        validators: ObjectProvider<QueryValidator>
    ): DefaultQueryValidationFilter = DefaultQueryValidationFilter(
        validators.orderedStream().toList(),
        conceptValidators?.orderedStream()?.toList().orEmpty(),
        registeredModelValidators(),
        conceptExclusions?.orderedStream()?.toList().orEmpty()
    )

    /** Bounded scope owned and closed by the application context. */
    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    public fun arcApplicationCoroutineScope(properties: ArcProperties): ArcApplicationCoroutineScope =
        ArcApplicationCoroutineScope(properties.coroutineParallelism, properties.coroutineQueueCapacity)

    /** The real coroutine-first command pipeline. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcCommandPipeline(
        handlers: CommandHandlerRegistry,
        filters: ObjectProvider<CommandFilter>,
        scopes: ObjectProvider<CommandExecutionScope>,
        responseHandlers: ObjectProvider<CommandResponseValueHandler>,
        contextValuesProviders: ObjectProvider<CommandContextValuesProvider>,
        properties: ArcProperties
    ): CommandPipeline = DefaultCommandPipeline(
        handlers,
        filters.orderedStream().toList(),
        scopes.orderedStream().toList(),
        responseHandlers.orderedStream().toList(),
        contextValuesProviders.orderedStream().toList(),
        properties.commandScopeCompletionTimeout,
        responsePreflights?.orderedStream()?.toList().orEmpty()
    )

    /** Java-friendly asynchronous facade over the command pipeline. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcAsyncCommandPipeline(
        pipeline: CommandPipeline,
        coroutineScope: ArcApplicationCoroutineScope
    ): AsyncCommandPipeline = AsyncCommandPipeline.fromCoroutineScope(pipeline, coroutineScope)

    /** Caller-thread Java facade; callers supply options explicitly, without application-scope dispatch. */
    @Bean
    @ConditionalOnMissingBean(BlockingCommandPipeline::class)
    public fun arcBlockingCommandPipeline(pipeline: CommandPipeline): BlockingCommandPipeline =
        BlockingCommandPipeline(pipeline)

    /** Caller-thread one-shot Java facade; callers supply options explicitly. */
    @Bean
    @ConditionalOnMissingBean(BlockingQueryPipeline::class)
    public fun arcBlockingQueryPipeline(pipeline: QueryPipeline): BlockingQueryPipeline =
        BlockingQueryPipeline(pipeline)

    /** Aggregates application renderer beans; the registry supplies fallback only for otherwise unhandled values. */
    @Bean
    @ConditionalOnMissingBean(QueryRenderers::class)
    public fun arcQueryRenderers(renderers: ObjectProvider<QueryRendererFor<*>>): QueryRenderers =
        DefaultQueryRenderers(renderers.orderedStream().toList())

    /** Aggregates ordered typed read-model interceptor beans. */
    @Bean
    @ConditionalOnMissingBean(ReadModelInterceptors::class)
    public fun arcReadModelInterceptors(interceptors: ObjectProvider<InterceptReadModel<*>>): ReadModelInterceptors =
        DefaultReadModelInterceptors(interceptors.orderedStream().toList())

    /** Aggregates pluggable observable emission guard beans. */
    @Bean
    @ConditionalOnMissingBean(ObservableQueryEmissionGuards::class)
    public fun arcObservableQueryEmissionGuards(
        guards: ObjectProvider<GuardObservableQueryEmission>
    ): ObservableQueryEmissionGuards = DefaultObservableQueryEmissionGuards(
        guards.orderedStream().toList(),
        emissionGuardMapper?.ifAvailable ?: io.cratis.arc.json.ArcObjectMapper.create()
    )

    /** Tracks observable-query connection and subscription health. */
    @Bean
    @ConditionalOnMissingBean(QueryHealthTracker::class)
    public fun arcQueryHealthTracker(): QueryHealthTracker = DefaultQueryHealthTracker()

    /** Arbitrates command-side read-model resolver beans by declared or fallback ownership. */
    @Bean
    @ConditionalOnMissingBean(ReadModelForCommandResolverRegistry::class)
    public fun arcReadModelForCommandResolverRegistry(
        resolvers: ObjectProvider<CanResolveReadModelForCommand>
    ): ReadModelForCommandResolverRegistry = ReadModelForCommandResolverRegistry(resolvers.orderedStream().toList())

    /** The real coroutine-first one-shot query pipeline. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcQueryPipeline(
        performers: QueryPerformerRegistry,
        filters: ObjectProvider<QueryFilter>,
        renderers: QueryRenderers,
        interceptors: ReadModelInterceptors
    ): QueryPipeline = DefaultQueryPipeline(performers, filters.orderedStream().toList(), renderers, interceptors)

    /** The real coroutine-first observable query pipeline. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcObservableQueryPipeline(
        performers: QueryPerformerRegistry,
        filters: ObjectProvider<QueryFilter>,
        renderers: QueryRenderers,
        interceptors: ReadModelInterceptors,
        emissionGuards: ObservableQueryEmissionGuards
    ): ObservableQueryPipeline = DefaultObservableQueryPipeline(
        performers,
        filters.orderedStream().toList(),
        renderers = renderers,
        readModelInterceptors = interceptors,
        emissionGuards = emissionGuards
    )

    /** Java-friendly asynchronous facade over the one-shot query pipeline. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcAsyncQueryPipeline(
        pipeline: QueryPipeline,
        coroutineScope: ArcApplicationCoroutineScope
    ): AsyncQueryPipeline = AsyncQueryPipeline.fromCoroutineScope(pipeline, coroutineScope)

    /**
     * Derived types declared by the generated artifact modules, plus anything application registrars contribute.
     *
     * Populating this before Jackson reads anything is what makes `_derivedTypeId` resolvable; an empty registry
     * leaves every polymorphic value write-only.
     */
    @Bean
    @ConditionalOnMissingBean(DerivedTypeRegistry::class)
    public fun arcDerivedTypeRegistry(
        artifactModules: ArcArtifactModules,
        registrars: ObjectProvider<DerivedTypeRegistrar>
    ): DerivedTypeRegistry {
        val registry = ConcurrentDerivedTypeRegistry()
        artifactModules.modules.forEach { module ->
            ArcArtifactModuleRegistry.registerDerivedTypes(module, registry)
        }
        registrars.orderedStream().forEach { registrar -> registrar.registerDerivedTypes(registry) }
        return registry
    }

    /** Arc serializers and deserializers, discovered by Spring Boot's Jackson auto-configuration. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcJacksonModule(derivedTypes: DerivedTypeRegistry): ArcJacksonModule = ArcJacksonModule(derivedTypes)

}
