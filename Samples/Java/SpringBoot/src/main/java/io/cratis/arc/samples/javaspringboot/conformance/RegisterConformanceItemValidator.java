// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.javaspringboot.conformance;

import io.cratis.arc.commands.CommandContext;
import io.cratis.arc.java.BlockingCommandValidator;
import io.cratis.arc.results.ValidationResult;
import java.util.List;

/** Rejects an empty name, as the .NET fixture's FluentValidation NotEmpty rule does. */
public final class RegisterConformanceItemValidator implements BlockingCommandValidator<RegisterConformanceItem> {
    @Override
    public Class<RegisterConformanceItem> getCommandType() {
        return RegisterConformanceItem.class;
    }

    @Override
    public List<ValidationResult> validate(RegisterConformanceItem command, CommandContext context) {
        if (command.name() == null || command.name().isEmpty()) {
            return List.of(ValidationResult.error("A name is required.", List.of("name")));
        }
        return List.of();
    }
}
