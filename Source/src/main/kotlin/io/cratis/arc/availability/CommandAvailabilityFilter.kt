// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

import io.cratis.arc.commands.AuthorizationCommandFilter
import io.cratis.arc.commands.CommandContext
import io.cratis.arc.rehearsals.currentRehearsalContext
import io.cratis.arc.results.CommandResult
import org.slf4j.LoggerFactory

private val mapper = io.cratis.arc.json.ArcObjectMapper.create()

/** The data of a command as a decision reads it: camel-cased names, as they are on the wire. */
internal fun commandArguments(command: Any): Any? = try {
    @Suppress("UNCHECKED_CAST")
    mapper.convertValue(command, Map::class.java) as Map<String, Any?>
} catch (error: Exception) {
    null
}

private const val RETRY_MESSAGE = "The availability could not be decided. Try again."

/** Refuses a command that is not available to the caller, before authorization, validation and the handler. */
public class CommandAvailabilityFilter(private val service: AvailabilityService) : AuthorizationCommandFilter {
    private val logger = LoggerFactory.getLogger(CommandAvailabilityFilter::class.java)

    override suspend fun execute(context: CommandContext): CommandResult<*> {
        val part = service.partOfCommand(context.commandType.name) ?: return CommandResult.success(context.correlationId)
        val decision = try {
            service.decide(AvailabilityCaller(context.tenantId, context.principal, emptyMap(), currentRehearsalContext()), part, commandArguments(context.command))
        } catch (error: AvailabilityFailure) {
            logger.warn("Availability of {} could not be decided", part.name, error)
            return CommandResult.retryable(context.correlationId, RETRY_MESSAGE)
        }
        return if (decision.isAvailable) {
            CommandResult.success(context.correlationId)
        } else {
            logger.debug("{} is not available ({})", part.name, decision.causes.ifEmpty { listOf(decision.reason) }.joinToString("; "))
            CommandResult.unauthorized(context.correlationId, decision.reason)
        }
    }
}
