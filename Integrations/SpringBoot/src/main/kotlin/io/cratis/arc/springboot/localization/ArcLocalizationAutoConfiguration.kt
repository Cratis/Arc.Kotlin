// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot.localization

import jakarta.servlet.DispatcherType
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean

/** Installs request localization only when an application supplies an [ArcLocalization] policy. */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(name = ["jakarta.servlet.Filter"])
@ConditionalOnBean(ArcLocalization::class)
public class ArcLocalizationAutoConfiguration {
    @Bean
    internal fun arcLocalizationFilterRegistration(
        localization: ArcLocalization
    ): FilterRegistrationBean<ArcLocalizationFilter> = FilterRegistrationBean(ArcLocalizationFilter(localization)).also {
        it.setName("arcLocalizationFilter")
        it.order = -120 // Before correlation and Spring Security, including their error responses.
        it.setDispatcherTypes(DispatcherType.REQUEST, DispatcherType.ASYNC, DispatcherType.ERROR)
        it.isAsyncSupported = true
        it.addUrlPatterns("/*")
    }
}
