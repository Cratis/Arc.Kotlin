// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.authentication.AsyncRolesProvider
import io.cratis.arc.authentication.Authentication
import io.cratis.arc.authentication.AuthenticationHandler
import io.cratis.arc.authentication.AuthenticationRequestContext
import io.cratis.arc.authentication.AuthenticationResult
import io.cratis.arc.authentication.ClaimsTransformation
import io.cratis.arc.authentication.ClaimsTransformationResult
import io.cratis.arc.authentication.RolesProvider
import io.cratis.arc.authentication.RolesResult
import io.cratis.arc.authorization.ArcPrincipal
import java.util.concurrent.CompletableFuture
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.FilteredClassLoader
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order

internal class ArcClaimsEnrichmentHostingTests {
    private val runner = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(ArcAutoConfiguration::class.java))
        .withUserConfiguration(Enrichment::class.java)
        .withClassLoader(FilteredClassLoader("jakarta.servlet", "org.springframework.security"))

    @Test
    fun `beans are applied by the authentication service in order, transformations first`() {
        runner.run { context ->
            val authentication = context.getBean(Authentication::class.java)

            val principal = runBlocking { authentication.handleAuthentication(AuthenticationRequestContext()) }.principal!!

            assertEquals(listOf("Viewer", "FromTransformation", "Editor", "Admin", "FromJava"), principal.roles.toList())
        }
    }

    @Configuration(proxyBeanMethods = false)
    internal open class Enrichment {
        @Bean
        open fun credential(): AuthenticationHandler =
            AuthenticationHandler { AuthenticationResult.succeeded(ArcPrincipal("Ada", true, setOf("Viewer"), "ada")) }

        @Bean
        open fun transformation(): ClaimsTransformation = ClaimsTransformation { principal, _ ->
            ClaimsTransformationResult.succeeded(ArcPrincipal(principal.name, true, principal.roles + "FromTransformation", principal.id))
        }

        @Bean
        @Order(2)
        open fun admin(): RolesProvider = RolesProvider { _, _ -> RolesResult.provided(listOf("Admin")) }

        @Bean
        @Order(1)
        open fun editor(): RolesProvider = RolesProvider { _, _ -> RolesResult.provided(listOf("Editor")) }

        @Bean
        open fun fromJava(): AsyncRolesProvider =
            AsyncRolesProvider { _, _ -> CompletableFuture.completedFuture(RolesResult.provided(listOf("FromJava"))) }
    }
}
