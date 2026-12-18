// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.commands

import io.cratis.arc.results.CommandResult

/** Checks a command's complete response before any response value handler runs. */
public fun interface CommandResponsePreflight {
    /** Returns a refusal message or `null` to accept the response. [values] are in declaration order. */
    public fun refusal(context: CommandContext, values: List<Any>): String?
}
