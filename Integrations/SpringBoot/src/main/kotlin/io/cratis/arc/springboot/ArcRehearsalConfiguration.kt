// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.auditing.Audit
import io.cratis.arc.auditing.AuditTelemetry
import io.cratis.arc.auditing.LoggingAudit
import io.cratis.arc.auditing.RehearsalAuditing
import io.cratis.arc.authorization.AuthorizationPolicyRegistry
import io.cratis.arc.rehearsals.RehearsalAvailability
import io.cratis.arc.rehearsals.RehearsalDefinition
import io.cratis.arc.rehearsals.RehearsalSelection
import io.cratis.arc.rehearsals.Rehearsals
import io.cratis.arc.springboot.rehearsals.RehearsalConfiguration
import io.cratis.arc.switching.DefaultSwitchingPolicy
import io.cratis.arc.switching.SwitchingDiscovery
import io.cratis.arc.switching.SwitchingPolicy
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.SmartInitializingSingleton
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.ApplicationListener
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment

/**
 * Rehearsals: the declared rehearsals (every [RehearsalDefinition] bean), the switching policy, what callers may select,
 * the configuration of every rehearsal, and auditing. Request resolution is servlet hosting, in [ArcWebAutoConfiguration]. Imported by [ArcAutoConfiguration]; every bean backs off for an
 * application bean of its type.
 */
@Configuration(proxyBeanMethods = false)
public class ArcRehearsalConfiguration {
    /** The rehearsals the application declares as [RehearsalDefinition] beans. Fails startup on a duplicate name. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcRehearsals(definitions: ObjectProvider<RehearsalDefinition>): Rehearsals = Rehearsals(definitions.orderedStream().toList())

    /**
     * Decides each rehearsal from what it declares: its availability gates, with the caller's production audiences (through
     * the application's availability, when it has one), then its authorization policy (an Arc authorization policy).
     */
    @Bean
    @ConditionalOnMissingBean
    public fun arcSwitchingPolicy(
        availability: ObjectProvider<RehearsalAvailability>,
        policies: ObjectProvider<AuthorizationPolicyRegistry>,
        environment: Environment
    ): SwitchingPolicy = DefaultSwitchingPolicy(
        availability.ifAvailable,
        policies.ifAvailable,
        ArcProperties.isDevelopmentHost(environment)
    )

    /** Writes audited actions to the `audit` logging category, and to OpenTelemetry when a telemetry bean is present. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcAudit(telemetry: ObjectProvider<AuditTelemetry>): Audit = LoggingAudit(telemetry.getIfAvailable { AuditTelemetry.NONE })

    /** Decides what is audited about rehearsals, and tags the request span with its rehearsal. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcRehearsalAuditing(audit: Audit, telemetry: ObjectProvider<AuditTelemetry>): RehearsalAuditing =
        RehearsalAuditing(audit, telemetry.getIfAvailable { AuditTelemetry.NONE })

    /** What a caller may select, for the confirmation endpoint AuthProxy calls. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcRehearsalSelection(
        rehearsals: Rehearsals,
        policy: SwitchingPolicy,
        properties: ArcProperties,
        environment: Environment
    ): RehearsalSelection =
        RehearsalSelection(rehearsals, policy, properties.switching.toOptions(), ArcProperties.isDevelopmentHost(environment))

    /** What a caller can switch, for `GET /.cratis/me`. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcSwitchingDiscovery(
        selection: RehearsalSelection,
        rehearsals: Rehearsals,
        properties: ArcProperties,
        environment: Environment
    ): SwitchingDiscovery = SwitchingDiscovery(
        selection,
        rehearsals,
        properties.switching.toOptions(),
        ArcProperties.isDevelopmentHost(environment)
    )

    /** The configuration of production and of every rehearsal, at `rehearsals.<Name>.<key>`. */
    @Bean
    @ConditionalOnMissingBean
    public fun arcRehearsalConfiguration(environment: Environment, rehearsals: Rehearsals): RehearsalConfiguration =
        RehearsalConfiguration(environment, rehearsals)

    /** Warns, once the beans are created, about the deprecated override settings, which grant nothing. Never fatal. */
    @Bean
    public fun arcDeprecatedSwitchingSettingsReport(properties: ArcProperties): SmartInitializingSingleton =
        SmartInitializingSingleton { deprecatedSwitchingSettingsReports(properties.switching).forEach { switchingLogger.warn(it) } }

    /** Logs, once started, the integrations that use production's configuration in a rehearsal. Information only. */
    @Bean
    public fun arcRehearsalConfigurationReport(configuration: RehearsalConfiguration): ApplicationListener<ApplicationReadyEvent> =
        ApplicationListener {
            configuration.fallingBackToProduction().forEach { (rehearsal, integration) ->
                logger.info(
                    "'{}' has no configuration of its own in the rehearsal '{}' and uses production's '{}'. " +
                        "Set it under 'rehearsals.{}.{}' to give the rehearsal its own",
                    integration.name,
                    rehearsal,
                    integration.section,
                    rehearsal,
                    integration.section
                )
            }
        }

    private companion object {
        val logger = LoggerFactory.getLogger(RehearsalConfiguration::class.java)
        val switchingLogger = LoggerFactory.getLogger(ArcRehearsalConfiguration::class.java)
    }
}
