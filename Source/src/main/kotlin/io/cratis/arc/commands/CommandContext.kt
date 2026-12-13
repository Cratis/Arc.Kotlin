// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.commands

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.metadata.CommandEventMetadata
import io.cratis.arc.rehearsals.RehearsalContext
import io.cratis.arc.results.ValidationResultSeverity
import java.util.Collections
import java.util.LinkedHashMap
import java.util.UUID

/** Immutable context carried explicitly through every command execution stage. */
public class CommandContext @JvmOverloads constructor(
    /** Correlation identifier for the execution. */
    public val correlationId: UUID,
    /** Command instance being executed. */
    public val command: Any,
    /** Runtime command type used for generated-handler lookup. */
    public val commandType: Class<*>,
    /** Identity on whose behalf the command runs. */
    public val principal: ArcPrincipal,
    /** Host tenant identifier, when available. */
    public val tenantId: String? = null,
    /** Host tenant namespace, when available. */
    public val tenantNamespace: String? = null,
    /** Maximum validation severity allowed without rejecting execution. */
    public val allowedValidationSeverity: ValidationResultSeverity? = null,
    /** Resolver scoped to this command execution. */
    public val serviceResolver: ServiceResolver,
    /** Whether a host may expose retained exception details. */
    public val exposeExceptionDetails: Boolean = false,
    /** Client response identified while processing the handler return value. */
    public val response: Any? = null,
    /** Immutable named values contributed before scopes and filters run. */
    values: Map<String, Any> = emptyMap(),
    /** Immutable ordered values produced by the command's `provide` phase. */
    providedValues: Collection<Any> = emptyList(),
    /** Key resolved by the generated command handler, used for command-side read-model lookup. */
    public val commandKey: Any? = (command as? CommandKeyProvider)?.commandKey()
) {
    private var executionTokenValue: CommandExecutionToken? = null
    private var eventMetadataValue: CommandEventMetadata? = null
    private var rehearsalValue: RehearsalContext = RehearsalContext.PRODUCTION

    /**
     * The rehearsal the command runs in, captured from the coroutine when the pipeline created the context; production
     * for a manually created context. Integrations that do not run in the command's coroutine read it from here.
     */
    public val rehearsal: RehearsalContext
        get() = rehearsalValue

    /** Opaque identity of this pipeline execution frame, or `null` for a manually created context. */
    public val executionToken: CommandExecutionToken?
        get() = executionTokenValue

    /** Event defaults composed for the selected command, or `null` when none are declared. */
    public val eventMetadata: CommandEventMetadata?
        get() = eventMetadataValue

    public val values: Map<String, Any> = Collections.unmodifiableMap(LinkedHashMap(values))
    public val providedValues: List<Any> = java.util.List.copyOf(providedValues)
    init {
        require(commandType.isInstance(command)) {
            "Command of type '${command.javaClass.name}' is not an instance of '${commandType.name}'."
        }
    }

    internal fun attachEventMetadata(metadata: CommandEventMetadata?): CommandContext = apply {
        check(eventMetadataValue == null) { "Command event metadata can only be attached once." }
        eventMetadataValue = metadata
    }

    internal fun attachRehearsal(rehearsal: RehearsalContext): CommandContext = apply {
        rehearsalValue = rehearsal
    }

    internal fun attachExecutionToken(token: CommandExecutionToken): CommandContext = apply {
        check(executionTokenValue == null || executionTokenValue === token) {
            "A command context cannot change execution ownership."
        }
        executionTokenValue = token
    }

    internal fun withResponse(value: Any?): CommandContext = CommandContext(
        correlationId,
        command,
        commandType,
        principal,
        tenantId,
        tenantNamespace,
        allowedValidationSeverity,
        serviceResolver,
        exposeExceptionDetails,
        value,
        values,
        providedValues,
        commandKey
    ).also { copy ->
        copy.attachRehearsal(rehearsalValue)
        eventMetadataValue?.let(copy::attachEventMetadata)
        executionTokenValue?.let(copy::attachExecutionToken)
    }

    internal fun withProvidedValues(values: Collection<Any>): CommandContext = CommandContext(
        correlationId,
        command,
        commandType,
        principal,
        tenantId,
        tenantNamespace,
        allowedValidationSeverity,
        serviceResolver,
        exposeExceptionDetails,
        response,
        this.values,
        values,
        commandKey
    ).also { copy ->
        copy.attachRehearsal(rehearsalValue)
        eventMetadataValue?.let(copy::attachEventMetadata)
        executionTokenValue?.let(copy::attachExecutionToken)
    }
}
