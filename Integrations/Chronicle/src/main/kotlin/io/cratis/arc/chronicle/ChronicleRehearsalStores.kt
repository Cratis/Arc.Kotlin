// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle

import io.cratis.arc.rehearsals.RehearsalContext
import io.cratis.chronicle.IEventStore

/**
 * Resolves the production store of [tenantNamespace] through [resolver], refusing a store of another namespace, then the
 * store [rehearsal] work runs in. `null` when no store can serve the namespace safely.
 */
internal suspend fun resolveRehearsalEventStore(
    resolver: TenantEventStoreResolver,
    rehearsals: ChronicleRehearsals,
    tenantNamespace: String?,
    rehearsal: RehearsalContext
): IEventStore? {
    val production = resolver.resolve(tenantNamespace)?.takeIf { store ->
        tenantNamespace == null || store.namespace == tenantNamespace
    } ?: return null
    return rehearsals.eventStoreFor(production, rehearsal)
}
