// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Whose audiences are asked for: the tenant, the user, and the rehearsal the request runs in (`null` for production).
 *
 * A rehearsal is a grant level of its own, next to tenant, user and system.
 */
public class AvailabilitySubject(
    public val tenant: String?,
    public val user: String?,
    public val rehearsal: String?
) {
    /** The subject of [tenant] and [user] in production. */
    @JvmOverloads
    public constructor(tenant: String? = null, user: String? = null) : this(tenant, user, null)

    public operator fun component1(): String? = tenant

    public operator fun component2(): String? = user

    public operator fun component3(): String? = rehearsal

    /** A copy with another [tenant] or [user], in the same rehearsal. */
    public fun copy(tenant: String? = this.tenant, user: String? = this.user): AvailabilitySubject =
        AvailabilitySubject(tenant, user, rehearsal)

    /** A copy in [rehearsal]; `null` for production. */
    public fun withRehearsal(rehearsal: String?): AvailabilitySubject = AvailabilitySubject(tenant, user, rehearsal)

    override fun equals(other: Any?): Boolean =
        other is AvailabilitySubject && other.tenant == tenant && other.user == user && other.rehearsal == rehearsal

    override fun hashCode(): Int = listOf(tenant, user, rehearsal).hashCode()

    override fun toString(): String = "AvailabilitySubject(tenant=$tenant, user=$user, rehearsal=$rehearsal)"
}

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

/** A [SuspensionSource] that can also suspend paths for one rehearsal only, on top of the paths suspended everywhere. */
public interface RehearsalSuspensionSource {
    /** The paths suspended for requests that run in [rehearsal]. */
    public suspend fun suspendedIn(rehearsal: String): Collection<String>
}

/** A source that tells when it changed, so open observers decide again. */
public interface AvailabilityChangeSource {
    /** Registers [listener]; the returned handle removes it. */
    public fun onChanged(listener: Runnable): AutoCloseable
}

/** Audiences by tenant, by user, by rehearsal and for the system, and suspended paths, in memory, for specifications and samples. */
public class InMemoryAvailability : AudienceSource, SuspensionSource, RehearsalSuspensionSource, AvailabilityChangeSource {
    private val tenants = ConcurrentHashMap<String, MutableSet<String>>()
    private val users = ConcurrentHashMap<String, MutableSet<String>>()
    private val rehearsals = ConcurrentHashMap<String, MutableSet<String>>()
    private val rehearsalSuspensions = ConcurrentHashMap<String, MutableSet<String>>()
    private val system: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val suspendedPaths: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val listeners = CopyOnWriteArraySet<Runnable>()

    /** Grants [audience] to every caller of [tenant]. */
    public fun grantToTenant(tenant: String, audience: String): Unit = add(tenants, tenant, audience)

    /** Grants [audience] to [user]. */
    public fun grantToUser(user: String, audience: String): Unit = add(users, user, audience)

    /** Grants [audience] to every request that runs in [rehearsal], whatever its name casing. */
    public fun grantToRehearsal(rehearsal: String, audience: String): Unit = add(rehearsals, key(rehearsal), audience)

    /** Withdraws [audience] from [rehearsal]. */
    public fun withdrawFromRehearsal(rehearsal: String, audience: String): Unit = remove(rehearsals, key(rehearsal), audience)

    /** Suspends the [path], and every part below it, for requests that run in [rehearsal]. */
    public fun suspendInRehearsal(rehearsal: String, path: String): Unit = add(rehearsalSuspensions, key(rehearsal), path)

    /** Resumes the [path] in [rehearsal]. */
    public fun resumeInRehearsal(rehearsal: String, path: String): Unit = remove(rehearsalSuspensions, key(rehearsal), path)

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
        (
            subject.tenant?.let { tenants[it] }.orEmpty() + subject.user?.let { users[it] }.orEmpty() +
                subject.rehearsal?.let { rehearsals[key(it)] }.orEmpty() + system
            ).toSet()

    override suspend fun suspended(): Collection<String> = suspendedPaths.toList()

    override suspend fun suspendedIn(rehearsal: String): Collection<String> = rehearsalSuspensions[key(rehearsal)]?.toList().orEmpty()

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

    private fun key(rehearsal: String) = rehearsal.lowercase(Locale.ROOT)
}
