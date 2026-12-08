// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

/** Whose audiences are asked for. */
public data class AvailabilitySubject(public val tenant: String? = null, public val user: String? = null)

/** Who holds which audience. Throwing means the audiences cannot be decided, which is never a denial. */
public fun interface AudienceSource {
    /** The audiences [subject] holds. */
    public suspend fun grants(subject: AvailabilitySubject): Collection<String>
}

/** The paths an operator suspended. */
public fun interface SuspensionSource {
    /** The suspended paths. */
    public suspend fun suspended(): Collection<String>
}

/** A source that tells when it changed, so open observers decide again. */
public interface AvailabilityChangeSource {
    /** Registers [listener]; the returned handle removes it. */
    public fun onChanged(listener: Runnable): AutoCloseable
}

/** Audiences by tenant, by user and for the system, and suspended paths, in memory, for specifications and samples. */
public class InMemoryAvailability : AudienceSource, SuspensionSource, AvailabilityChangeSource {
    private val tenants = ConcurrentHashMap<String, MutableSet<String>>()
    private val users = ConcurrentHashMap<String, MutableSet<String>>()
    private val system: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val suspendedPaths: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val listeners = CopyOnWriteArraySet<Runnable>()

    /** Grants [audience] to every caller of [tenant]. */
    public fun grantToTenant(tenant: String, audience: String): Unit = add(tenants, tenant, audience)

    /** Grants [audience] to [user]. */
    public fun grantToUser(user: String, audience: String): Unit = add(users, user, audience)

    /** Grants [audience] to every caller. */
    public fun grantToSystem(audience: String) { system += audience; changed() }

    /** Withdraws [audience] from every caller. */
    public fun withdrawFromSystem(audience: String) { system -= audience; changed() }

    /** Withdraws [audience] from [tenant]. */
    public fun withdrawFromTenant(tenant: String, audience: String): Unit = remove(tenants, tenant, audience)

    /** Withdraws [audience] from [user]. */
    public fun withdrawFromUser(user: String, audience: String): Unit = remove(users, user, audience)

    /** Suspends the [path], and every part below it. */
    public fun suspend(path: String) { suspendedPaths += path; changed() }

    /** Resumes the [path]. */
    public fun resume(path: String) { suspendedPaths -= path; changed() }

    override suspend fun grants(subject: AvailabilitySubject): Collection<String> =
        (subject.tenant?.let { tenants[it] }.orEmpty() + subject.user?.let { users[it] }.orEmpty() + system).toSet()

    override suspend fun suspended(): Collection<String> = suspendedPaths.toList()

    override fun onChanged(listener: Runnable): AutoCloseable {
        listeners += listener
        return AutoCloseable { listeners -= listener }
    }

    private fun add(map: ConcurrentHashMap<String, MutableSet<String>>, key: String, audience: String) {
        map.computeIfAbsent(key) { ConcurrentHashMap.newKeySet() } += audience
        changed()
    }

    private fun remove(map: ConcurrentHashMap<String, MutableSet<String>>, key: String, audience: String) {
        map[key]?.remove(audience)
        changed()
    }

    private fun changed() = listeners.forEach(Runnable::run)
}
