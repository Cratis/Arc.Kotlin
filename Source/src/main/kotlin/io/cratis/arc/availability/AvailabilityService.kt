// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.commands.CommandHandler
import io.cratis.arc.metadata.CommandDescriptor
import io.cratis.arc.metadata.QueryDescriptor
import io.cratis.arc.queries.QueryPerformer
import io.cratis.arc.rehearsals.RehearsalAvailability
import io.cratis.arc.rehearsals.RehearsalContext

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

/** Who is asking: the tenant, the principal, and the rehearsal context of the request. */
public class AvailabilityCaller(
    public val tenantId: String?,
    public val principal: ArcPrincipal,
    /** Further values that always come from the server, such as the caller's remote address. */
    public val ambient: Map<String, Any?>,
    /** The rehearsal the request runs in and the availability overrides it carries. */
    public val rehearsal: RehearsalContext
) {
    /** A caller in production. */
    @JvmOverloads
    public constructor(tenantId: String?, principal: ArcPrincipal, ambient: Map<String, Any?> = emptyMap()) :
        this(tenantId, principal, ambient, RehearsalContext.PRODUCTION)
}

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
 * It also decides the availability gates of rehearsals, with the caller's production audiences.
 */
public class AvailabilityService(
    public val options: AvailabilityOptions,
    private val commands: () -> Collection<CommandHandler>,
    private val queries: () -> Collection<QueryPerformer>,
    private val segmentsToSkip: () -> Int = { 0 }
) : RehearsalAvailability {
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

    /** The audiences the application declares: those of the definition and those its gates name, sorted (ordinal). */
    public val declaredAudiences: Set<String> by lazy {
        val named = LinkedHashSet<String>(definition.audiences.keys)
        (parts.flatMap(AvailabilityPart::gates) + definition.blocks.values + definition.scopes.values).forEach { audiencesOf(it, named) }
        named.sorted().toCollection(LinkedHashSet())
    }

    /** The entries availability overrides are encoded against: the declared audiences, then every module, feature and slice path. */
    public val overrideManifest: AvailabilityOverrideManifest by lazy {
        AvailabilityOverrideManifest.from(declaredAudiences, parts.flatMap(AvailabilityLayers::pathsOf))
    }

    private fun audiencesOf(expression: AvailabilityExpression, into: MutableSet<String>) {
        when (expression) {
            is AvailabilityExpression.For -> into += expression.audience
            is AvailabilityExpression.Not -> into += expression.audience
            is AvailabilityExpression.All -> expression.items.forEach { audiencesOf(it, into) }
            is AvailabilityExpression.Any -> expression.items.forEach { audiencesOf(it, into) }
            is AvailabilityExpression.When, is AvailabilityExpression.With -> Unit
        }
    }

    /** What [context] layers on top of production: the rehearsal preset and the overrides it may apply. */
    public fun layers(context: RehearsalContext): AvailabilityLayers = AvailabilityLayers.of(context, overrideManifest, declaredAudiences)

    /** What `GET /.cratis/availability/model` reports for a request in [context]. */
    public fun model(context: RehearsalContext): AvailabilityModel = AvailabilityModel(
        layers(context).overrides,
        declaredAudiences.map { name ->
            val description = definition.audiences[name]
            AvailabilityAudienceModel(name, description.orEmpty(), if (description != null) "definition" else "gate")
        },
        overrideManifest.version,
        overrideManifest.entries
    )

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
    public suspend fun decide(caller: AvailabilityCaller, part: AvailabilityPart, arguments: Any? = null): AvailabilityDecision =
        decide(caller, layers(caller.rehearsal), part, arguments)

    /**
     * Whether every one of the [gates] holds for [principal] in [tenantId], with the audiences it holds in production: the
     * subject carries no rehearsal and neither a preset nor overrides apply. No gates, or a gate that cannot be decided,
     * is not available.
     */
    override suspend fun isAvailableTo(principal: ArcPrincipal, tenantId: String?, gates: List<AvailabilityExpression>): Boolean {
        if (gates.isEmpty()) return false
        val environment = environmentOf(AvailabilityCaller(tenantId, principal), AvailabilityLayers.NONE, null, includeSuspensions = false)
        return try {
            gatesHold(gates, environment)
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            throw AvailabilityFailure("The availability of a rehearsal could not be decided", error)
        }
    }

    private suspend fun environmentOf(
        caller: AvailabilityCaller,
        layers: AvailabilityLayers,
        arguments: Any?,
        includeSuspensions: Boolean = true
    ): AvailabilityEnvironment {
        val ambient = HashMap<String, Any?>(caller.ambient)
        ambient["tenant"] = caller.tenantId ?: AbsentValue
        ambient["identity"] = mapOf("user" to caller.principal.name, "isSystem" to false)
        if (arguments != null) ambient["arguments"] = arguments
        val rehearsal = caller.rehearsal.name?.value()
        val subject = AvailabilitySubject(caller.tenantId, caller.principal.name, rehearsal)
        return try {
            val source = options.suspensionSource.takeIf { includeSuspensions }
            val suspended = source?.suspended()?.toList().orEmpty() +
                if (rehearsal != null && source is RehearsalSuspensionSource) source.suspendedIn(rehearsal) else emptyList()
            AvailabilityEnvironment(
                ambient = ambient,
                audiences = options.audienceSource?.let { audiences -> { layers.applyTo(audiences.grants(subject)) } }
                    ?: { layers.applyTo(emptySet()) },
                values = definition.values,
                blocks = definition.blocks,
                conditions = definition.conditions,
                suspended = suspended
            )
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            throw AvailabilityFailure("The availability could not be decided", error)
        }
    }

    private suspend fun decide(caller: AvailabilityCaller, layers: AvailabilityLayers, part: AvailabilityPart, arguments: Any?): AvailabilityDecision {
        val environment = environmentOf(caller, layers, arguments)
        // A suspension comes first and is never overridable, neither a real one nor one of the rehearsal preset.
        if (isSuspendedBy(part, environment.suspended) || layers.suspendsByPreset(part)) {
            return AvailabilityDecision(isAvailable = false, isSuspended = true)
        }
        // What the caller switched for its own request comes next, whatever the gates say.
        when (layers.switchOf(part)) {
            AvailabilitySwitch.Off -> return AvailabilityDecision(false, causes = listOf(SWITCHED_OFF))
            AvailabilitySwitch.On -> return AvailabilityDecision(true)
            AvailabilitySwitch.None -> Unit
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
    public suspend fun unavailable(caller: AvailabilityCaller, part: String? = null, arguments: Any? = null): List<UnavailablePart> {
        val layers = layers(caller.rehearsal)
        return parts.filter { part == null || it.name == part }.mapNotNull { candidate ->
            val decision = decide(caller, layers, candidate, arguments)
            if (decision.isAvailable) null else UnavailablePart(candidate.name, candidate.module, candidate.feature, candidate.slice, decision.reason!!)
        }
    }

    /** The availability tree of the application as a TypeScript module, for clients to navigate. */
    public fun tree(): String = renderAvailabilityTree(parts)

    /** Tells when audiences or suspensions change, so open observers decide again; the handle stops it. */
    public fun onChanged(listener: Runnable): AutoCloseable {
        val sources = setOfNotNull(options.audienceSource, options.suspensionSource).filterIsInstance<AvailabilityChangeSource>().distinct()
        val handles = sources.map { it.onChanged(listener) }
        return AutoCloseable { handles.forEach(AutoCloseable::close) }
    }

    private companion object {
        const val SWITCHED_OFF = "switched off by the availability overrides of the request"
    }

}
