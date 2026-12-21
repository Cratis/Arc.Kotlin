// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.test.context.runner.ApplicationContextRunner

internal class ArcRoleSettingsTests {
    private val runner = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(ArcAutoConfiguration::class.java))

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = [
        "$REHEARSAL_ROLES | * | *",
        "$REHEARSAL_ROLES | ** | **",
        "$REHEARSAL_ROLES | Tester,,* | *",
        "$REHEARSAL_ROLES[0] | \u00a0**\u00a0 | \u00a0**\u00a0",
        "$DISCOVERY_ROLES | * | *",
        "$DISCOVERY_ROLES | Auditor,** | **",
        "$DISCOVERY_ROLES | '' | ''",
        "$DISCOVERY_ROLES | Auditor, | ''",
    ])
    fun `binding rejects blank and reserved role names`(property: String, configured: String, invalidRole: String) {
        runner.withPropertyValues("$property=$configured").run { context ->
            assertThat(context).hasFailed()
            assertThat(context.startupFailure).rootCause()
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessageContaining("${property.substringBefore('[')}: '$invalidRole'")
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = [
        "$REHEARSAL_ROLES | '' | ''",
        "$REHEARSAL_ROLES | ' , , ' | ''",
        "$REHEARSAL_ROLES | ' Tester ,, Developer, ' | Tester,Developer",
        "$REHEARSAL_ROLES[0] | \u00a0 | ''",
        "$REHEARSAL_ROLES[0] | '' | ''",
    ])
    fun `rehearsal role lists can be empty and ignore blank entries`(property: String, configured: String, effective: String) {
        runner.withPropertyValues("$property=$configured").run { context ->
            assertThat(context).hasNotFailed()
            val roles = context.getBean(ArcProperties::class.java).switching.rehearsalRolesToResolve()
            assertThat(roles).containsExactlyElementsOf(effective.split(',').filter(String::isNotEmpty))
        }
    }

    @Test
    @Suppress("DEPRECATION")
    fun `ordinary role names bind without changing case`() {
        runner.withPropertyValues("$REHEARSAL_ROLES=Tester", "$DISCOVERY_ROLES=Auditor").run { context ->
            assertThat(context).hasNotFailed()
            val properties = context.getBean(ArcProperties::class.java)
            assertThat(properties.switching.rehearsalRoles).containsExactly("Tester")
            assertThat(properties.introspection.roles).isEqualTo("Auditor")
        }
    }

    @Test
    fun `servlet application refuses a reserved rehearsal role at startup`() {
        assertThatThrownBy {
            SpringApplicationBuilder(ArcRehearsalRolesHostingTests.Application::class.java)
                .run("--server.address=127.0.0.1", "--server.port=0", "--$REHEARSAL_ROLES=**").close()
        }.rootCause()
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("$REHEARSAL_ROLES: '**'")
    }
}

private const val REHEARSAL_ROLES = "cratis.arc.switching.rehearsal-roles"
private const val DISCOVERY_ROLES = "cratis.arc.introspection.roles"
