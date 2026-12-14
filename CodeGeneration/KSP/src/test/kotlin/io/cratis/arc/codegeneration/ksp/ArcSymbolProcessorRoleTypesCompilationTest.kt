// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.codegeneration.ksp

import com.tschuchort.compiletesting.JvmCompilationResult
import com.tschuchort.compiletesting.KotlinCompilation
import com.tschuchort.compiletesting.SourceFile
import com.tschuchort.compiletesting.kspProcessorOptions
import com.tschuchort.compiletesting.kspWithCompilation
import com.tschuchort.compiletesting.symbolProcessorProviders
import com.tschuchort.compiletesting.useKsp2
import io.cratis.arc.artifacts.ArcArtifactModule
import java.io.File
import java.nio.file.Files
import org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** A role declared as a type is named by its class, or by its `@RoleName`, wherever `@Roles` lists it. */
@OptIn(ExperimentalCompilerApi::class)
internal class ArcSymbolProcessorRoleTypesCompilationTest {
    @TempDir lateinit var work: File

    @Test
    fun `role classes and role names are both read from Roles`() {
        val result = compile()

        assertEquals(KotlinCompilation.ExitCode.OK, result.exitCode, result.messages)
        val module = result.classLoader.loadClass("io.cratis.arc.generated.RoleTypesArcArtifactModule")
            .getDeclaredConstructor().newInstance() as ArcArtifactModule
        val commands = module.commandHandlers.associate { it.metadata.name to it.metadata.authorization.roles }

        assertEquals(listOf("Maintainer"), commands["ByType"])
        assertEquals(listOf("maintainer-v1"), commands["ByPinnedType"])
        assertEquals(listOf("legacy", "Maintainer", "Auditor"), commands["Mixed"])
        assertEquals(listOf("Maintainer"), commands["Repeated"])
    }

    private fun compile(): JvmCompilationResult =
        KotlinCompilation().apply {
            workingDir = Files.createTempDirectory(work.toPath(), "arc-ksp-").toFile()
            useKsp2()
            sources = listOf(
                SourceFile.kotlin(
                    "RoleTypes.kt",
                    """
                    package role.fixtures

                    import io.cratis.arc.artifacts.Command
                    import io.cratis.arc.authorization.Role
                    import io.cratis.arc.authorization.RoleName
                    import io.cratis.arc.authorization.Roles

                    public class Maintainer : Role("Runs the workspace")

                    @RoleName("maintainer-v1")
                    public class PinnedMaintainer : Role()

                    public class Auditor : Role()

                    @Command
                    @Roles(types = [Maintainer::class])
                    public data class ByType(public val value: String) {
                        public fun handle(): String = value
                    }

                    @Command
                    @Roles(types = [PinnedMaintainer::class])
                    public data class ByPinnedType(public val value: String) {
                        public fun handle(): String = value
                    }

                    @Command
                    @Roles("legacy", types = [Maintainer::class, Auditor::class])
                    public data class Mixed(public val value: String) {
                        public fun handle(): String = value
                    }

                    @Command
                    @Roles(types = [Maintainer::class])
                    @Roles(types = [Maintainer::class])
                    public data class Repeated(public val value: String) {
                        public fun handle(): String = value
                    }
                    """.trimIndent()
                )
            )
            inheritClassPath = true
            symbolProcessorProviders = mutableListOf(ArcSymbolProcessorProvider())
            kspProcessorOptions = mutableMapOf("arc.moduleName" to "RoleTypes")
            kspWithCompilation = true
            messageOutputStream = System.out
        }.compile()
}
