// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.artifacts.ArcArtifactModule
import io.cratis.arc.availability.AvailabilityDefinition
import io.cratis.arc.availability.AvailabilityExpression
import io.cratis.arc.availability.AvailabilityOptions
import io.cratis.arc.availability.AvailabilityService
import io.cratis.arc.availability.InMemoryAvailability
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.request
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

@SpringBootTest(classes = [ArcAvailabilityHostingTests.Application::class])
@AutoConfigureMockMvc
internal class ArcAvailabilityHostingTests {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var memory: InMemoryAvailability

    @Autowired
    lateinit var service: AvailabilityService

    @AfterEach
    fun reset() {
        memory.withdrawFromSystem("Plus")
    }

    @Test
    fun `a gated command is refused as not available with the reason and 403`() {
        execute(post(COMMAND_ROUTE).json("""{"value":"hello"}"""))
            .andExpect(status().isForbidden)
            .andExpect(jsonPath("$.isAuthorized").value(false))
            .andExpect(jsonPath("$.authorizationFailureReason").value("NotAvailable"))
    }

    @Test
    fun `the command runs once the audience is granted`() {
        memory.grantToSystem("Plus")
        execute(post(COMMAND_ROUTE).json("""{"value":"hello"}"""))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.isSuccess").value(true))
    }

    @Test
    fun `a command with no gate is left alone`() {
        execute(post(SECURED_ROUTE).json("""{"value":"one"}"""))
            .andExpect(status().isForbidden)
            .andExpect(jsonPath("$.authorizationFailureReason").value(org.hamcrest.Matchers.not("NotAvailable")))
    }

    @Test
    fun `the application describes its structure as an availability tree`() {
        val tree = service.tree()
        assertTrue(tree.contains("export const availability = {"))
        assertTrue(tree.contains("JavaFixtureCommand: 'io.cratis.arc.springboot.JavaFixtureArcArtifactModule\$JavaFixtureCommand'"))
        assertFalse(tree.contains("AvailableParts"))
    }

    private fun execute(requestBuilder: MockHttpServletRequestBuilder): ResultActions {
        val initial = mockMvc.perform(requestBuilder).andExpect(request().asyncStarted()).andReturn()
        return mockMvc.perform(asyncDispatch(initial))
    }

    private fun MockHttpServletRequestBuilder.json(value: String): MockHttpServletRequestBuilder =
        contentType(MediaType.APPLICATION_JSON).content(value)

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = [ServletWebSecurityAutoConfiguration::class, UserDetailsServiceAutoConfiguration::class])
    class Application {
        @Bean
        fun javaFixtureModule(): ArcArtifactModule = JavaFixtureArcArtifactModule()

        @Bean
        fun memory(): InMemoryAvailability = InMemoryAvailability()

        @Bean
        fun availability(memory: InMemoryAvailability): AvailabilityOptions = AvailabilityOptions(
            AvailabilityDefinition(
                parts = mapOf(
                    "io.cratis.arc.springboot.JavaFixtureArcArtifactModule\$JavaFixtureCommand" to
                        listOf(AvailabilityExpression.availableFor("Plus"))
                )
            ),
            memory,
            memory
        )
    }

    private companion object {
        const val COMMAND_ROUTE = "/api/fixtures/java-fixture-command"
        const val SECURED_ROUTE = "/api/fixtures/secured-command"
    }
}
