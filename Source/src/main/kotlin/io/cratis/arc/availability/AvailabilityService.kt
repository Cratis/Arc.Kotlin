// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.commands.CommandHandler
import io.cratis.arc.metadata.CommandDescriptor
import io.cratis.arc.metadata.QueryDescriptor
import io.cratis.arc.queries.QueryPerformer

/** A command or read model that is not available to the caller, as clients know it. */
public data class UnavailablePart(
    public val name: String,
    public val module: String,
    public val feature: String,
    public val slice: String,
    public val reason: String
)

/** What `/.cratis/availability` carries: what is not available to the caller. */
public data class AvailableParts(public val unavailable: List<UnavailablePart>)

/** Who is asking: the tenant, the principal. */
public class AvailabilityCaller @JvmOverloads constructor(
    public val tenantId: String?,
    public val principal: ArcPrincipal,
    /** Further values that always come from the server, such as the caller's remote address. */
    public val ambient: Map<String, Any?> = emptyMap()
)

/** The module, feature (dotted for sub-features) and slice of the segments of a namespace. */
public fun sliceLocation(segments: List<String>): Triple<String, String, String> = when (segments.size) {
    0 -> Triple("", "", "")
    1 -> Triple("", "", segments[0])
    2 -> Triple("", segments[0], segments[1])
    else -> Triple(segments[0], segments.subList(1, segments.size - 1).joinToString("."), segments.last())
}

/**
 * Decides every command and query over the caller; one gate, run before everything else.
 *
 * The commands and queries are read the first time they are needed, so a host can register them after this exists.
 */
public class AvailabilityService(
    public val options: AvailabilityOptions,
    private val commands: () -> Collection<CommandHandler>,
    private val queries: () -> Collection<QueryPerformer>,
    private val segmentsToSkip: () -> Int = { 0 }
) {
    /** Decides the given commands and queries. */
    @JvmOverloads
    public constructor(
        options: AvailabilityOptions,
        commands: Collection<CommandHandler>,
        queries: Collection<QueryPerformer>,
        segmentsToSkip: Int = 0
    ) : this(options, { commands }, { queries }, { segmentsToSkip })

    private val definition = options.definition
    private val commandTypes: Map<String, Class<*>> by lazy { commands().associate { it.metadata.typeName to it.commandType } }

    private fun gatesOfType(type: Class<*>?): List<AvailabilityExpression> = type?.let(::availabilityGatesOf).orEmpty()

    // A read model is found through the class loader of the application, which owns the performers.
    private fun ownerType(name: String): Class<*>? = try {
        Class.forName(name, false, queries().firstOrNull()?.javaClass?.classLoader ?: javaClass.classLoader)
    } catch (_: ClassNotFoundException) {
        null
    } catch (_: LinkageError) {
        null
    }
    private val byCommand: Map<String, AvailabilityPart> by lazy {
        commands().associate { handler -> handler.metadata.typeName to commandPart(handler.metadata) }
    }
    private val byQuery: Map<String, AvailabilityPart> by lazy {
        queries().filter { it.descriptor.explicitPath != AVAILABILITY_ROUTE }
            .associate { performer -> performer.descriptor.fullyQualifiedName to queryPart(performer.descriptor) }
    }

    /** Every command and query of the application as an availability part, sorted by name. */
    public val parts: List<AvailabilityPart> by lazy { (byCommand.values + byQuery.values).sortedBy(AvailabilityPart::name) }

    private fun scopesOf(segments: List<String>): List<AvailabilityExpression> {
        val namespace = segments.joinToString(".")
        return definition.scopes.entries
            .filter { namespace == it.key || namespace.startsWith(it.key + ".") }
            .sortedWith(compareBy({ it.key.length }, { it.key }))
            .map { it.value }
    }

    private fun commandPart(descriptor: CommandDescriptor): AvailabilityPart {
        val (module, feature, slice) = sliceLocation(descriptor.location.drop(segmentsToSkip()))
        return AvailabilityPart(
            descriptor.typeName, AvailabilityPartKind.Command, module, feature, slice,
            scopesOf(descriptor.location) + gatesOfType(commandTypes[descriptor.typeName]) + definition.parts[descriptor.typeName].orEmpty()
        )
    }

    private fun queryPart(descriptor: QueryDescriptor): AvailabilityPart {
        val (module, feature, slice) = sliceLocation(descriptor.location.drop(segmentsToSkip()))
        return AvailabilityPart(
            descriptor.fullyQualifiedName, AvailabilityPartKind.ReadModel, module, feature, slice,
            scopesOf(descriptor.location) + gatesOfType(ownerType(descriptor.declaringTypeName)) +
                definition.parts[descriptor.declaringTypeName].orEmpty() + definition.parts[descriptor.fullyQualifiedName].orEmpty(),
            descriptor.declaringTypeName
        )
    }

    /** The part of a command type, or `null` for one availability does not cover. */
    public fun partOfCommand(commandTypeName: String): AvailabilityPart? = byCommand[commandTypeName]

    /** The part of a query by its fully qualified name, or `null` for one availability does not cover. */
    public fun partOfQuery(fullyQualifiedName: String): AvailabilityPart? = byQuery[fullyQualifiedName]

    /** Decides [part] for [caller] over the [arguments] it is asked with. Throws [AvailabilityFailure] when it cannot be decided. */
    @JvmOverloads
    public suspend fun decide(caller: AvailabilityCaller, part: AvailabilityPart, arguments: Any? = null): AvailabilityDecision {
        val ambient = HashMap<String, Any?>(caller.ambient)
        ambient["tenant"] = caller.tenantId ?: AbsentValue
        ambient["identity"] = mapOf("user" to caller.principal.name, "isSystem" to false)
        if (arguments != null) ambient["arguments"] = arguments
        val subject = AvailabilitySubject(caller.tenantId, caller.principal.name)
        val environment = try {
            AvailabilityEnvironment(
                ambient = ambient,
                audiences = options.audienceSource?.let { source -> { source.grants(subject) } },
                values = definition.values,
                blocks = definition.blocks,
                conditions = definition.conditions,
                suspended = options.suspensionSource?.suspended()?.toList().orEmpty()
            )
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            throw AvailabilityFailure("The availability could not be decided", error)
        }
        return try {
            decideAvailability(part, environment)
        } catch (error: AvailabilityFailure) {
            throw error
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            throw AvailabilityFailure("The availability could not be decided", error)
        }
    }

    /** The parts that are not available to [caller]; one part, with its data, when [part] is given. */
    @JvmOverloads
    public suspend fun unavailable(caller: AvailabilityCaller, part: String? = null, arguments: Any? = null): List<UnavailablePart> =
        parts.filter { part == null || it.name == part }.mapNotNull { candidate ->
            val decision = decide(caller, candidate, arguments)
            if (decision.isAvailable) null else UnavailablePart(candidate.name, candidate.module, candidate.feature, candidate.slice, decision.reason!!)
        }

    /** The availability tree of the application as a TypeScript module, for clients to navigate. */
    public fun tree(): String = renderAvailabilityTree(parts)

    /** Tells when audiences or suspensions change, so open observers decide again; the handle stops it. */
    public fun onChanged(listener: Runnable): AutoCloseable {
        val sources = setOfNotNull(options.audienceSource, options.suspensionSource).filterIsInstance<AvailabilityChangeSource>().distinct()
        val handles = sources.map { it.onChanged(listener) }
        return AutoCloseable { handles.forEach(AutoCloseable::close) }
    }

}
