// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle

import io.cratis.arc.rehearsals.RehearsalContext
import io.cratis.arc.rehearsals.RehearsalDefinition
import io.cratis.arc.rehearsals.RehearsalName
import io.cratis.arc.rehearsals.RehearsalTrust
import io.cratis.arc.rehearsals.Rehearsals
import io.cratis.chronicle.IEventStore
import io.cratis.chronicle.branches
import io.cratis.chronicle.branches.IBranch
import io.cratis.chronicle.branches.IBranches
import io.cratis.chronicle.events.EventContext
import io.cratis.chronicle.spring.ResolvedEventStore
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import org.slf4j.LoggerFactory
import io.cratis.chronicle.branches.RehearsalName as ChronicleRehearsalName

/**
 * Connects the application's declared rehearsals to Chronicle: work in a rehearsal appends to, and reads from, the
 * rehearsal's event store, and each rehearsal is registered with its merge setting before it is first used.
 *
 * Chronicle keeps a rehearsal as a namespace of its own, `{namespace}~{rehearsal}`; [IBranches.forRehearsal] opens the
 * event store as seen from within it.
 */
public class ChronicleRehearsals @JvmOverloads constructor(
    private val rehearsals: Rehearsals = Rehearsals.NONE,
    private val branchesOf: (IEventStore) -> IBranches = ::branchesOfStore
) {
    private val registrations = ConcurrentHashMap<String, Deferred<Unit>>()

    /**
     * The event store [rehearsal] work runs in: [production] itself for production, otherwise the rehearsal's event store
     * of the same namespace, registered with its merge setting first.
     */
    public suspend fun eventStoreFor(production: IEventStore, rehearsal: RehearsalContext): IEventStore {
        val definition = rehearsal.rehearsal ?: return production
        register(production, definition)
        return branchesOf(production).forRehearsal(ChronicleRehearsalName(definition.name.value()))
    }

    /** Registers every declared rehearsal in the namespace of [production]; a failure is logged and retried on first use. */
    public suspend fun registerAll(production: IEventStore) {
        rehearsals.all.forEach { register(production, it) }
    }

    /**
     * Registers [rehearsal] in the namespace of [production] once. A failed registration is logged and forgotten, so the
     * next use tries again; Chronicle registers a rehearsal on its first append anyway, with merging off.
     */
    public suspend fun register(production: IEventStore, rehearsal: RehearsalDefinition) {
        val key = "${production.name}\n${production.namespace}\n${rehearsal.name.physicalName}"
        val registration = CompletableDeferred<Unit>()
        val existing = registrations.putIfAbsent(key, registration)
        if (existing != null) {
            existing.await()
            return
        }
        try {
            branchesOf(production).registerRehearsal(ChronicleRehearsalName(rehearsal.name.value()), rehearsal.chronicle.allowMerge)
            logger.info(
                "Registered the rehearsal '{}' in namespace '{}' with merging {}",
                rehearsal.name.value(),
                production.namespace,
                if (rehearsal.chronicle.allowMerge) "allowed" else "not allowed"
            )
            registration.complete(Unit)
        } catch (exception: CancellationException) {
            registrations.remove(key, registration)
            registration.complete(Unit)
            throw exception
        } catch (exception: Exception) {
            registrations.remove(key, registration)
            registration.complete(Unit)
            logger.warn("The rehearsal '{}' could not be registered in namespace '{}'", rehearsal.name.value(), production.namespace, exception)
        }
    }

    /**
     * The rehearsal context work handling an event with [context] runs in: the event's rehearsal, so a reactor resolves the
     * rehearsal's configuration rather than production's. An undeclared rehearsal still runs in its own rehearsal, with no
     * preset. Production events run in production.
     */
    public fun contextOf(context: EventContext): RehearsalContext =
        contextOfRehearsal(context.rehearsal?.value ?: rehearsalOfNamespace(context.namespace))

    /**
     * The rehearsal context work in [branch] runs in: the rehearsal the branch was started from, so work in a branch of a
     * rehearsal resolves the rehearsal's configuration; production for a branch of production.
     */
    public fun contextOf(branch: IBranch): RehearsalContext =
        contextOfRehearsal(branch.origin.takeUnless { it.equals(MAIN_ORIGIN, ignoreCase = true) })

    /**
     * The rehearsal context work delivered from [namespace] runs in: the rehearsal the namespace addresses, or production
     * for a production namespace or a branch of production. An undeclared rehearsal still runs in its own rehearsal.
     */
    public fun contextOfNamespace(namespace: String): RehearsalContext = contextOfRehearsal(rehearsalOfNamespace(namespace))

    /** The declared rehearsal named [name], case-insensitively, or `null` when the application does not declare it. */
    public fun find(name: String): RehearsalDefinition? = rehearsals.find(name)

    internal fun branchesFor(store: IEventStore): IBranches = branchesOf(store)

    private fun contextOfRehearsal(name: String?): RehearsalContext {
        if (name == null) return RehearsalContext.PRODUCTION
        val definition = rehearsals.find(name) ?: RehearsalDefinition(RehearsalName(name))
        return RehearsalContext(definition, trust = RehearsalTrust.Scope)
    }

    public companion object {
        // The Spring Boot starter's event store forwards to the store of the current namespace, which knows its branches.
        private fun branchesOfStore(store: IEventStore): IBranches = ((store as? ResolvedEventStore)?.current ?: store).branches

        /** The separator between a namespace and its rehearsal and branch. */
        public const val SEPARATOR: Char = '~'

        /** The origin of a branch started from production. */
        public const val MAIN_ORIGIN: String = "Main"

        /** The namespace the rehearsal [rehearsal] of [namespace] is addressed as: `{namespace}~{rehearsal}`, lowercased. */
        @JvmStatic
        public fun namespaceOf(namespace: String, rehearsal: RehearsalName): String =
            "$namespace$SEPARATOR${rehearsal.physicalName}"

        /** The production namespace of [namespace], which may address a rehearsal or a branch. */
        @JvmStatic
        public fun productionOf(namespace: String): String = namespace.substringBefore(SEPARATOR)

        /** The physical rehearsal name [namespace] addresses, or `null` for production or a branch of production. */
        @JvmStatic
        public fun rehearsalOfNamespace(namespace: String): String? {
            val parts = namespace.split(SEPARATOR)
            if (parts.size < 2) return null
            val rehearsal = parts[1]
            // A branch of production is addressed `{namespace}~main~{branch}`.
            return rehearsal.takeIf { it.isNotEmpty() && it.lowercase(Locale.ROOT) != "main" && RehearsalName.isValid(it) }
        }

        private val logger = LoggerFactory.getLogger(ChronicleRehearsals::class.java)
    }
}
