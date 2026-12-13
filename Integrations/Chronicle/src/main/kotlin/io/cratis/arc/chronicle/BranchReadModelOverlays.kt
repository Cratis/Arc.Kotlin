// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

@file:JvmName("BranchReadModelOverlays")

package io.cratis.arc.chronicle

import io.cratis.arc.rehearsals.RehearsalName
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlay
import io.cratis.chronicle.branches.IBranch

/**
 * The [ReadModelOverlay] that reads the read models of a branch on top of those of its origin: a branch of production
 * reads production as it was at the fork point, a branch of a rehearsal sees the rehearsal live.
 *
 * Enter it with [io.cratis.arc.rehearsals.readmodels.withReadModelOverlay] to query the branch, or run the work in the
 * branch with [RehearsalBranches.runIn], which enters it too.
 */
@JvmName("of")
public fun IBranch.readModelOverlay(): ReadModelOverlay =
    if (origin.equals(ChronicleRehearsals.MAIN_ORIGIN, ignoreCase = true)) {
        ReadModelOverlay.forBranch(id.value, null, forkPoint.takeIf { it.isActualValue && it.value >= 0 }?.value)
    } else {
        ReadModelOverlay.forBranch(id.value, RehearsalName(origin), null)
    }
