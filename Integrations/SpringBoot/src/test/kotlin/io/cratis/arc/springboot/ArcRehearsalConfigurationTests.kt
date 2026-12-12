// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.auditing.Audit
import io.cratis.arc.auditing.LoggingAudit
import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.rehearsals.RehearsalDefinition
import io.cratis.arc.rehearsals.RehearsalName
import io.cratis.arc.rehearsals.Rehearsals
import io.cratis.arc.rehearsals.rehearsal
import io.cratis.arc.springboot.rehearsals.RehearsalConfiguration
import io.cratis.arc.springboot.rehearsals.RehearsalIntegration
import io.cratis.arc.switching.AvailabilityOverridePermission
import io.cratis.arc.switching.SwitchingPolicy
import java.time.Duration
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner

class ArcRehearsalConfigurationTests {
    private val runner = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(ArcAutoConfiguration::class.java))

    class PartnerApi {
        var baseUrl: String = ""
        var timeout: Duration = Duration.ZERO
    }

    class PartnerClient(val baseUrl: String?) : AutoCloseable {
        var closed = false
        override fun close() {
            closed = true
        }
    }

    @Test
    fun `the declared rehearsals are collected from their beans and nothing can be switched by default`() {
        runner
            .withBean("staging", RehearsalDefinition::class.java, { rehearsal("Staging") })
            .withBean("demo", RehearsalDefinition::class.java, { rehearsal("Demo") })
            .run { context ->
                assertEquals(listOf("Demo", "Staging"), context.getBean(Rehearsals::class.java).all.map { it.name.value() })
                assertThat(context.getBean(Audit::class.java)).isInstanceOf(LoggingAudit::class.java)
                val policy = context.getBean(SwitchingPolicy::class.java)
                val caller = ArcPrincipal("ada", true)
                assertFalse(policy.canSelectRehearsal(caller, rehearsal("Staging")))
                assertEquals(AvailabilityOverridePermission.None, policy.overridePermissionFor(caller))
            }
    }

    @Test
    fun `the switching settings configure the default policy`() {
        runner
            .withPropertyValues(
                "cratis.arc.switching.allow-rehearsal-switching=true",
                "cratis.arc.switching.rehearsal-roles=Tester",
                "cratis.arc.switching.override-permission=widen"
            )
            .run { context ->
                val policy = context.getBean(SwitchingPolicy::class.java)
                assertTrue(policy.canSelectRehearsal(ArcPrincipal("ada", true, setOf("Tester")), rehearsal("Staging")))
                assertFalse(policy.canSelectRehearsal(ArcPrincipal("bob", true), rehearsal("Staging")))
                assertEquals(AvailabilityOverridePermission.Widen, policy.overridePermissionFor(ArcPrincipal("bob", true)))
            }
    }

    @Test
    fun `an application policy and audit replace the defaults`() {
        val policy = object : SwitchingPolicy {
            override fun canSelectRehearsal(principal: ArcPrincipal, rehearsal: RehearsalDefinition) = true
            override fun overridePermissionFor(principal: ArcPrincipal) = AvailabilityOverridePermission.Narrow
        }
        val audit = Audit { }
        runner
            .withBean(SwitchingPolicy::class.java, { policy })
            .withBean(Audit::class.java, { audit })
            .run { context ->
                assertSame(policy, context.getBean(SwitchingPolicy::class.java))
                assertSame(audit, context.getBean(Audit::class.java))
            }
    }

    @Test
    fun `two rehearsals with the same name fail startup`() {
        runner
            .withBean("staging", RehearsalDefinition::class.java, { rehearsal("Staging") })
            .withBean("other", RehearsalDefinition::class.java, { rehearsal("STAGING") })
            .run { context ->
                assertThat(context).hasFailed()
                assertThat(context.startupFailure).hasStackTraceContaining("The rehearsal 'STAGING' is declared more than once")
            }
    }

    @Test
    fun `an unknown override permission fails startup`() {
        runner
            .withPropertyValues("cratis.arc.switching.override-permission=everything")
            .run { context -> assertThat(context).hasFailed() }
    }

    @Test
    fun `a rehearsal reads its own values and falls back to production for the rest`() {
        runner
            .withBean("staging", RehearsalDefinition::class.java, { rehearsal("Staging") })
            .withBean("demo", RehearsalDefinition::class.java, { rehearsal("Demo") })
            .withPropertyValues(
                "partner-api.base-url=https://api.partner.com",
                "partner-api.timeout=30s",
                "rehearsals.Staging.partner-api.base-url=https://sandbox.partner.com"
            )
            .run { context ->
                val configuration = context.getBean(RehearsalConfiguration::class.java)
                val options = configuration.options("partner-api", PartnerApi::class.java)
                val staging = RehearsalName("staging")
                assertEquals("https://api.partner.com", options.production.baseUrl)
                assertEquals("https://sandbox.partner.com", options.forRehearsal(staging).baseUrl)
                assertEquals(Duration.ofSeconds(30), options.forRehearsal(staging).timeout)
                assertEquals("https://api.partner.com", options.forRehearsal(RehearsalName("Demo")).baseUrl)
                assertTrue(configuration.hasOwnSection(staging, "partner-api"))
                assertFalse(configuration.hasOwnSection(RehearsalName("Demo"), "partner-api"))
                assertEquals(
                    listOf(RehearsalName("Demo") to RehearsalIntegration("PartnerApi", "partner-api")),
                    configuration.fallingBackToProduction()
                )
                assertEquals("rehearsals.Staging.partner-api", RehearsalConfiguration.keyFor(RehearsalName("Staging"), "partner-api"))
            }
    }

    @Test
    fun `a service per rehearsal is created once from the section as the rehearsal sees it and closed with the application`() {
        runner
            .withBean("staging", RehearsalDefinition::class.java, { rehearsal("Staging") })
            .withPropertyValues("partner-api.base-url=https://api.partner.com", "rehearsals.Staging.partner-api.base-url=https://sandbox.partner.com")
            .run { context ->
                val configuration = context.getBean(RehearsalConfiguration::class.java)
                configuration.instances("PartnerClient", "partner-api") { section -> PartnerClient(section.value("base-url")) }.use { clients ->
                    val staging = clients.forRehearsal(RehearsalName("Staging"))
                    assertEquals("https://sandbox.partner.com", staging.baseUrl)
                    assertSame(staging, clients.forRehearsal(RehearsalName("STAGING")))
                    assertEquals("https://api.partner.com", clients.production.baseUrl)
                    assertNull(configuration.section("partner-api", null).value("missing"))
                    clients.close()
                    assertTrue(staging.closed)
                }
            }
    }
}
