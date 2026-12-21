// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.queries

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe query performer registry with exact-name lookup.
 *
 * Registration fails for a caller-identity query that is not declared in the single supported form.
 *
 * @property reservedRequestKeys Request keys the host is configured to read, beyond [QueryCallerIdentity.HOST_REQUEST_KEYS].
 */
public class ConcurrentQueryPerformerRegistry @JvmOverloads constructor(
    private val reservedRequestKeys: Collection<String> = emptyList()
) : QueryPerformerRegistry {
    private val performers = ConcurrentHashMap<FullyQualifiedQueryName, QueryPerformer>()
    private val registryVersion = AtomicLong()

    override val version: Long
        get() = registryVersion.get()

    override fun register(performer: QueryPerformer) {
        val descriptor = performer.descriptor
        QueryCallerIdentity.validate(descriptor, reservedRequestKeys)
        val queryName = performer.fullyQualifiedName
        descriptor.authorization.validateRoleRequirements(queryName.value)
        val existing = performers.putIfAbsent(queryName, performer)
        if (existing != null) throw DuplicateQueryPerformerException(queryName)
        registryVersion.incrementAndGet()
    }

    override fun find(queryName: FullyQualifiedQueryName): QueryPerformer? = performers[queryName]

    override fun snapshot(): List<QueryPerformer> =
        java.util.List.copyOf(performers.values.sortedBy { it.fullyQualifiedName.value })
}
