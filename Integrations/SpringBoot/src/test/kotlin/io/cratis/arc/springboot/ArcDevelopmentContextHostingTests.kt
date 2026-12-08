// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.artifacts.ArcArtifactModule
import org.hamcrest.Matchers.hasSize
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.request
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

@SpringBootTest(
    classes = [ArcDevelopmentContextHostingTests.Application::class],
    properties = [
        "cratis.arc.tenancy.header-name=x-tenant",
        "cratis.arc.development-context.replace-identity-headers=true",
        "cratis.arc.development-context.headers[0].name=x-client-id",
        "cratis.arc.development-context.headers[0].value={user.id}",
        "cratis.arc.development-context.headers[0].description=The subject",
        "cratis.arc.development-context.headers[1].name= ",
        "cratis.arc.development-context.headers[1].value=ignored"
    ]
)
@AutoConfigureMockMvc
internal class ArcDevelopmentContextHostingTests {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Test
    fun `the context names the tenant header and lists the named headers`() {
        val initial = mockMvc.perform(get(CONTEXT_ROUTE)).andExpect(request().asyncStarted()).andReturn()
        mockMvc.perform(asyncDispatch(initial))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.tenantHeader").value("x-tenant"))
            .andExpect(jsonPath("$.replaceIdentityHeaders").value(true))
            .andExpect(jsonPath("$.headers", hasSize<Any>(1)))
            .andExpect(jsonPath("$.headers[0].name").value("x-client-id"))
            .andExpect(jsonPath("$.headers[0].value").value("{user.id}"))
            .andExpect(jsonPath("$.headers[0].description").value("The subject"))
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = [ServletWebSecurityAutoConfiguration::class, UserDetailsServiceAutoConfiguration::class])
    class Application {
        @Bean
        fun emptyArtifactModule(): ArcArtifactModule = object : ArcArtifactModule(emptyList(), emptyList()) {}
    }
}

@SpringBootTest(classes = [ArcDevelopmentContextDefaultsHostingTests.Application::class])
@AutoConfigureMockMvc
internal class ArcDevelopmentContextDefaultsHostingTests {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Test
    fun `the context defaults to the default tenant header and no headers`() {
        val initial = mockMvc.perform(get(CONTEXT_ROUTE)).andExpect(request().asyncStarted()).andReturn()
        mockMvc.perform(asyncDispatch(initial))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.tenantHeader").value("x-cratis-tenant-id"))
            .andExpect(jsonPath("$.replaceIdentityHeaders").value(false))
            .andExpect(jsonPath("$.headers", hasSize<Any>(0)))
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = [ServletWebSecurityAutoConfiguration::class, UserDetailsServiceAutoConfiguration::class])
    class Application {
        @Bean
        fun emptyArtifactModule(): ArcArtifactModule = object : ArcArtifactModule(emptyList(), emptyList()) {}
    }
}

@SpringBootTest(
    classes = [ArcDevelopmentContextQueryHostingTests.Application::class],
    properties = ["cratis.arc.tenancy.resolvers=QUERY"]
)
@AutoConfigureMockMvc
internal class ArcDevelopmentContextQueryHostingTests {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Test
    fun `the context has no tenant header when the tenant is not selected by a header`() {
        val initial = mockMvc.perform(get(CONTEXT_ROUTE)).andExpect(request().asyncStarted()).andReturn()
        mockMvc.perform(asyncDispatch(initial))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.tenantHeader").doesNotExist())
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = [ServletWebSecurityAutoConfiguration::class, UserDetailsServiceAutoConfiguration::class])
    class Application {
        @Bean
        fun emptyArtifactModule(): ArcArtifactModule = object : ArcArtifactModule(emptyList(), emptyList()) {}
    }
}
