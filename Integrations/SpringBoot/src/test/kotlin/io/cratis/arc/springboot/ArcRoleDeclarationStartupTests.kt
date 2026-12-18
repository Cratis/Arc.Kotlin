// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.authorization.Role
import io.cratis.arc.authorization.RoleName
import kotlin.reflect.KClass
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner

internal class ArcRoleDeclarationStartupTests {
    private val runner = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(ArcAutoConfiguration::class.java))

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `conflicting declarations fail startup and name the role`(carriedRolesDiffer: Boolean) {
        val second = if (carriedRolesDiffer) Editor("Edits documents", listOf(Reader::class)) else Editor("Publishes documents")

        runner.withBean("firstEditor", Role::class.java, { Editor("Edits documents") })
            .withBean("secondEditor", Role::class.java, { second })
            .run { context ->
                assertThat(context).hasFailed()
                assertThat(context.startupFailure).hasStackTraceContaining("'workspace-editor'")
            }
    }

    @Test
    fun `a role that carries its own name fails startup and names the role`() {
        runner.withBean("selfCarryingEditor", Role::class.java, { Editor("Edits documents", listOf(Editor::class)) })
            .run { context ->
                assertThat(context).hasFailed()
                assertThat(context.startupFailure).hasStackTraceContaining("'workspace-editor'")
            }
    }

    @Test
    fun `identical role declarations allow startup`() {
        runner.withBean("firstEditor", Role::class.java, { Editor("Edits documents") })
            .withBean("secondEditor", Role::class.java, { Editor("Edits documents") })
            .run { context -> assertThat(context).hasNotFailed() }
    }

    @RoleName("workspace-editor")
    private class Editor(description: String, carries: List<KClass<out Role>> = emptyList()) : Role(description, carries)

    private class Reader : Role()
}
