// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.
@file:Suppress("DEPRECATION")

package io.cratis.arc.springboot

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.cratis.arc.switching.AvailabilityOverridePermission
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner

/** The deprecated `rehearsal-roles`, `override-permission` and `override-roles` switching settings. */
class ArcDeprecatedSwitchingSettingsTests {
    private val runner = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(ArcAutoConfiguration::class.java))
    private val logger = LoggerFactory.getLogger(ArcRehearsalConfiguration::class.java) as ch.qos.logback.classic.Logger
    private val appender = ListAppender<ILoggingEvent>()

    @BeforeEach
    fun capture() {
        appender.start()
        logger.addAppender(appender)
    }

    @AfterEach
    fun release() {
        logger.detachAppender(appender)
        appender.stop()
    }

    private fun warnings(): List<String> = appender.list.filter { it.level == Level.WARN }.map(ILoggingEvent::getFormattedMessage)

    @Test
    fun `rehearsal roles bind as a comma-separated string and as a list`() {
        runner.withPropertyValues("cratis.arc.switching.rehearsal-roles=Tester, Developer").run { context ->
            assertEquals(listOf("Tester", "Developer"), context.getBean(ArcProperties::class.java).switching.toOptions().rehearsalRoles.map(String::trim))
        }
        runner.withPropertyValues("cratis.arc.switching.rehearsal-roles[0]=Tester", "cratis.arc.switching.rehearsal-roles[1]=Developer").run { context ->
            assertEquals(listOf("Tester", "Developer"), context.getBean(ArcProperties::class.java).switching.toOptions().rehearsalRoles)
        }
        assertEquals(emptyList<String>(), warnings())
    }

    @Test
    fun `the legacy override settings grant nothing and warn once`() {
        runner.withPropertyValues(
            "cratis.arc.switching.override-permission=widen",
            "cratis.arc.switching.override-roles=Tester"
        ).run { context ->
            val options = context.getBean(ArcProperties::class.java).switching.toOptions()
            assertEquals(AvailabilityOverridePermission.Widen, options.overridePermission)
            assertFalse(options.isSelectionOffered)
        }
        assertEquals(listOf(DEPRECATED_OVERRIDE_SETTINGS_WARNING), warnings())
    }

    @Test
    fun `an override permission that cannot be read is reported and does not stop the application`() {
        runner.withPropertyValues("cratis.arc.switching.override-permission=everything").run { context ->
            assertEquals(AvailabilityOverridePermission.None, context.getBean(ArcProperties::class.java).switching.toOptions().overridePermission)
        }
        assertEquals(listOf(DEPRECATED_OVERRIDE_SETTINGS_WARNING, UNREADABLE_OVERRIDE_PERMISSION), warnings())
    }

    @Test
    fun `none and blank override roles do not warn`() {
        runner.withPropertyValues(
            "cratis.arc.switching.override-permission=None",
            "cratis.arc.switching.override-roles= , ",
            "cratis.arc.switching.rehearsal-roles=Tester"
        ).run { }
        assertEquals(emptyList<String>(), warnings())
    }
}
