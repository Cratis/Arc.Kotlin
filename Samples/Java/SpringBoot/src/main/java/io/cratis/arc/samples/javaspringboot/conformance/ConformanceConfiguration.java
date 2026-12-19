// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.javaspringboot.conformance;

import io.cratis.arc.commands.CommandValidator;
import io.cratis.arc.java.BlockingCommandValidatorAdapter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Registers the conformance validator with Arc. */
@Configuration(proxyBeanMethods = false)
public class ConformanceConfiguration {
    /**
     * Adapts the ordinary Java validator to Arc's host-neutral command validation contract.
     *
     * @return The validator.
     */
    @Bean
    public CommandValidator<RegisterConformanceItem> registerConformanceItemValidator() {
        return new BlockingCommandValidatorAdapter<>(new RegisterConformanceItemValidator());
    }
}
