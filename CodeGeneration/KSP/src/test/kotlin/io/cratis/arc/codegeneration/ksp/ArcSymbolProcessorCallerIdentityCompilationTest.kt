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
import io.cratis.arc.metadata.QueryParameterSource
import java.io.File
import org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

@OptIn(ExperimentalCompilerApi::class)
internal class ArcSymbolProcessorCallerIdentityCompilationTest {
    @TempDir lateinit var work: File

    @Test
    fun `a caller identity string parameter compiles and is marked as filled from the caller`() {
        val result = compile(
            """
            @CallerIdentity(CallerIdentityPart.ID) id: String,
            @CallerIdentity(CallerIdentityPart.USER_NAME) userName: String,
            count: Int
            """.trimIndent()
        )

        assertEquals(KotlinCompilation.ExitCode.OK, result.exitCode, result.messages)
        val module = result.classLoader.loadClass("io.cratis.arc.generated.CallerArcArtifactModule")
            .getConstructor().newInstance() as ArcArtifactModule
        val sources = module.queryPerformers.single().descriptor.parameters.associate { it.name to it.source }
        assertEquals(
            mapOf(
                "id" to QueryParameterSource.CALLER_IDENTITY_ID,
                "userName" to QueryParameterSource.CALLER_IDENTITY_USER_NAME,
                "count" to QueryParameterSource.CLIENT
            ),
            sources
        )
    }

    @Test
    fun `the published manifest omits caller identity parameters while the runtime descriptors keep them`() {
        val result = compile(
            """
            @CallerIdentity(CallerIdentityPart.ID) id: String,
            count: Int
            """.trimIndent()
        )

        assertEquals(KotlinCompilation.ExitCode.OK, result.exitCode, result.messages)
        val manifest = work.walkTopDown().first { it.isFile && it.path.endsWith("META-INF/cratis/arc/Caller.json") }
        val names = io.cratis.arc.json.ArcObjectMapper.create().readTree(manifest).path("queries").values().single().path("parameters").values()
            .map { it.path("name").asString() }
        assertEquals(listOf("count"), names)
        val runtime = result.classLoader.loadClass("io.cratis.arc.generated.CallerArcArtifactModule")
            .getConstructor().newInstance() as ArcArtifactModule
        assertEquals(listOf("id", "count"), runtime.queryPerformers.single().descriptor.parameters.map { it.name })
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "@CallerIdentity(CallerIdentityPart.ID) callerId: String?",
            "@CallerIdentity(CallerIdentityPart.ID) callerId: Int",
            "@CallerIdentity(CallerIdentityPart.ID) callerId: List<String>",
            "@CallerIdentity(CallerIdentityPart.ID) callerId: String = \"x\"",
            "@CallerIdentity(CallerIdentityPart.ID) @FromServices callerId: String",
            "@CallerIdentity(CallerIdentityPart.ID) page: String",
            "@CallerIdentity(CallerIdentityPart.ID) TenantId: String",
            "@CallerIdentity(CallerIdentityPart.ID) sorting: String",
            "@CallerIdentity(CallerIdentityPart.ID) callerId: String, @CallerIdentity(CallerIdentityPart.USER_NAME) CALLERID: String",
            "@CallerIdentity(CallerIdentityPart.ID) callerId: String, CallerId: String",
            "@CallerIdentity(CallerIdentityPart.ID) callerId: String, caller_id: String",
            "@CallerIdentity(CallerIdentityPart.ID) caller_id: String, callerId: String",
            "@CallerIdentity(CallerIdentityPart.ID) page_size: String",
            "@CallerIdentity(CallerIdentityPart.ID) wait_for_first_result: String"
        ]
    )
    fun `an unsupported caller identity declaration fails code generation naming the parameter`(declaration: String) {
        val result = compile(declaration)

        assertNotEquals(KotlinCompilation.ExitCode.OK, result.exitCode, result.messages)
        assertTrue("caller-identity parameter" in result.messages, result.messages)
    }

    private fun compile(parameters: String): JvmCompilationResult =
        KotlinCompilation().apply {
            useKsp2()
            sources = listOf(
                SourceFile.kotlin(
                    "CallerQueries.kt",
                    """
                    package caller.fixtures

                    import io.cratis.arc.artifacts.FromServices
                    import io.cratis.arc.artifacts.ReadModel
                    import io.cratis.arc.queries.CallerIdentity
                    import io.cratis.arc.queries.CallerIdentityPart

                    @ReadModel
                    public data class CallerReadModel(public val value: String) {
                        public companion object {
                            public fun mine($parameters): CallerReadModel = CallerReadModel("x")
                        }
                    }
                    """.trimIndent()
                )
            )
            workingDir = File(work, "w${System.nanoTime()}").also { it.mkdirs() }
            inheritClassPath = true
            symbolProcessorProviders = mutableListOf(ArcSymbolProcessorProvider())
            kspProcessorOptions = mutableMapOf("arc.moduleName" to "Caller")
            kspWithCompilation = true
            messageOutputStream = System.out
        }.compile()
}
