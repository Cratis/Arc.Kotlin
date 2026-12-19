// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.kotlin.springboot.conformance

import io.cratis.arc.commands.CommandContext
import io.cratis.arc.commands.CommandValidator
import io.cratis.arc.results.ValidationResult
import org.springframework.stereotype.Component

/** Rejects an empty name, as the .NET fixture's FluentValidation NotEmpty rule does. */
@Component
public class RegisterConformanceItemValidator : CommandValidator<RegisterConformanceItem> {
    override val commandType: Class<RegisterConformanceItem> = RegisterConformanceItem::class.java

    override suspend fun validate(command: RegisterConformanceItem, context: CommandContext): List<ValidationResult> =
        if (command.name.isEmpty()) listOf(ValidationResult.error("A name is required.", listOf("name"))) else emptyList()
}
