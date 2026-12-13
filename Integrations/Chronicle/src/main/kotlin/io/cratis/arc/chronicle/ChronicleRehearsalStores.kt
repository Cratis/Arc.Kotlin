// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle

import io.cratis.arc.rehearsals.RehearsalContext
import io.cratis.chronicle.IEventStore
import io.cratis.chronicle.branches.IBranch

/**
 * Resolves the production store of [tenantNamespace] through [resolver], refusing a store of another namespace, then the
 * store the work runs in: the store of [branch] when the work runs in a branch of that namespace, otherwise the store of
 * [rehearsal]. `null` when no store can serve the namespace safely, including a branch of another namespace.
 */
internal suspend fun resolveRehearsalEventStore(
    resolver: TenantEventStoreResolver,
    rehearsals: ChronicleRehearsals,
    tenantNamespace: String?,
    rehearsal: RehearsalContext,
    branch: IBranch? = null
): IEventStore? {
    val production = resolver.resolve(tenantNamespace)?.takeIf { store ->
        tenantNamespace == null || store.namespace == tenantNamespace
    } ?: return null
    if (branch != null) {
        return branch.getEventStore().takeIf { ChronicleRehearsals.productionOf(branch.namespace) == production.namespace }
    }
    return rehearsals.eventStoreFor(production, rehearsal)
}
