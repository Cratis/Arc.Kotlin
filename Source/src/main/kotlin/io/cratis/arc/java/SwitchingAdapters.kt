// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.java

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.commands.await
import io.cratis.arc.rehearsals.RehearsalAccess
import io.cratis.arc.rehearsals.RehearsalDefinition
import io.cratis.arc.switching.AvailabilityOverridePermission
import io.cratis.arc.switching.SwitchingPolicy
import java.util.concurrent.CompletionStage

/** CompletionStage-based Java implementation surface for a [SwitchingPolicy]. */
public interface AsyncSwitchingPolicy {
    /** Whether [principal], in the tenant [tenantId] (`null` when not known), may select [rehearsal]. */
    public fun accessTo(principal: ArcPrincipal, tenantId: String?, rehearsal: RehearsalDefinition): CompletionStage<RehearsalAccess>

    /** How far [principal], in the tenant [tenantId], may override availability inside [rehearsal]. */
    public fun overridePermissionFor(
        principal: ArcPrincipal,
        tenantId: String?,
        rehearsal: RehearsalDefinition
    ): CompletionStage<AvailabilityOverridePermission>
}

/** Adapts an [AsyncSwitchingPolicy] to Arc's suspending [SwitchingPolicy]. */
public class AsyncSwitchingPolicyAdapter(private val policy: AsyncSwitchingPolicy) : SwitchingPolicy {
    override suspend fun accessTo(principal: ArcPrincipal, tenantId: String?, rehearsal: RehearsalDefinition): RehearsalAccess =
        policy.accessTo(principal, tenantId, rehearsal).await()

    override suspend fun overridePermissionFor(
        principal: ArcPrincipal,
        tenantId: String?,
        rehearsal: RehearsalDefinition
    ): AvailabilityOverridePermission = policy.overridePermissionFor(principal, tenantId, rehearsal).await()
}
