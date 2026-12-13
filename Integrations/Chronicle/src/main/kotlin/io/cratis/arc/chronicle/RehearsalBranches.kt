// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle

import io.cratis.arc.rehearsals.RehearsalCoroutineContext
import io.cratis.arc.rehearsals.currentRehearsalContext
import io.cratis.arc.rehearsals.enterRehearsalOnCurrentThread
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlays
import io.cratis.arc.tenancy.TenantContextBridge
import io.cratis.arc.tenancy.currentTenant
import io.cratis.chronicle.IEventStore
import io.cratis.chronicle.branches.BranchId
import io.cratis.chronicle.branches.BranchLease
import io.cratis.chronicle.branches.BranchName
import io.cratis.chronicle.branches.IBranch
import io.cratis.chronicle.branches.IBranches
import io.cratis.chronicle.eventSequences.EventSequenceNumber
import java.util.concurrent.Callable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withContext
import io.cratis.chronicle.branches.RehearsalName as ChronicleRehearsalName

/**
 * The branches an Arc application works with: those of the production namespace of the current tenant, with branches
 * started from the rehearsal the work runs in.
 *
 * Chronicle keeps the catalog of rehearsals and branches in the production namespace, so every call goes there. A branch
 * started while the work runs in the rehearsal `Staging` is a branch of `Staging`: it sees the rehearsal, not production.
 * Work that runs in a branch cannot start another branch ([BranchCannotStartInABranch]). A branch is never selected by
 * a caller: Arc ignores the `x-cratis-branch` header. Enter a branch with [runIn] to run work in it.
 *
 * ```kotlin
 * val lease = BranchLease(Duration.ofHours(4), Duration.ofDays(1))
 * val branch = branches.start(BranchName("Simulation"), BranchId(simulationId), lease, listOf("pricing"))
 * branches.runIn(branch) {
 *     commands.execute(ChangePrice(productId, price))
 *     prices.findAll()
 * }
 * ```
 *
 * @param eventStoreResolver Resolves the production event store of a tenant namespace.
 * @param rehearsals Registers the rehearsal a branch is started from and maps a branch to the rehearsal it belongs to.
 */
public class RehearsalBranches @JvmOverloads constructor(
    private val eventStoreResolver: TenantEventStoreResolver,
    private val rehearsals: ChronicleRehearsals = ChronicleRehearsals()
) : IBranches {
    override suspend fun registerRehearsal(rehearsal: ChronicleRehearsalName, allowMerge: Boolean) {
        production().registerRehearsal(rehearsal, allowMerge)
    }

    /**
     * Starts a branch of the rehearsal the work runs in, or of production outside a rehearsal.
     *
     * @throws BranchCannotStartInABranch The work runs in a branch.
     */
    override suspend fun start(name: BranchName, id: BranchId, lease: BranchLease, tags: List<String>): IBranch {
        refuseInBranch(name)
        val store = productionStore()
        val rehearsal = currentRehearsalContext().rehearsal ?: return rehearsals.branchesFor(store).start(name, id, lease, tags)
        rehearsals.register(store, rehearsal)
        return rehearsals.branchesFor(store).start(name, id, ChronicleRehearsalName(rehearsal.name.value()), lease, tags)
    }

    /**
     * Starts a branch of [rehearsal].
     *
     * @throws BranchCannotStartInABranch The work runs in a branch.
     */
    override suspend fun start(
        name: BranchName,
        id: BranchId,
        rehearsal: ChronicleRehearsalName,
        lease: BranchLease,
        tags: List<String>
    ): IBranch {
        refuseInBranch(name)
        return production().start(name, id, rehearsal, lease, tags)
    }

    override suspend fun get(name: BranchName, id: BranchId): IBranch? = production().get(name, id)

    override suspend fun getOpen(name: BranchName): List<IBranch> = production().getOpen(name)

    override fun forRehearsal(rehearsal: ChronicleRehearsalName): IEventStore =
        rehearsals.branchesFor(productionStoreOnCurrentThread()).forRehearsal(rehearsal)

    override suspend fun mergeRehearsal(rehearsal: ChronicleRehearsalName, events: List<EventSequenceNumber>) {
        production().mergeRehearsal(rehearsal, events)
    }

    /**
     * Runs [block] in [branch]: Arc commands it executes append to the branch's event store, its queries read the
     * branch's read models over those of its origin, and it resolves the configuration of the rehearsal the branch was
     * started from. A branch of production reads production as it was at the fork point.
     */
    public suspend fun <T> runIn(branch: IBranch, block: suspend CoroutineScope.() -> T): T =
        withContext(
            BranchCoroutineContext(branch) +
                RehearsalCoroutineContext(rehearsals.contextOf(branch)) +
                ReadModelOverlays.asContextElement(branch.readModelOverlay()),
            block
        )

    /**
     * Runs blocking [work] on the current thread in [branch], for Java: what [runIn] does for coroutines. Arc commands it
     * executes through the blocking command pipeline append to the branch's event store, and its queries read the
     * branch's read models.
     */
    public fun <T> callIn(branch: IBranch, work: Callable<T>): T =
        enterBranchOnCurrentThread(branch).use {
            enterRehearsalOnCurrentThread(rehearsals.contextOf(branch)).use {
                ReadModelOverlays.enter(branch.readModelOverlay()).use { work.call() }
            }
        }

    private suspend fun refuseInBranch(name: BranchName) {
        currentBranch()?.let { throw BranchCannotStartInABranch(name, it.namespace) }
    }

    private suspend fun production(): IBranches = rehearsals.branchesFor(productionStore())

    private suspend fun productionStore(): IEventStore = productionStoreFor(currentTenant()?.value() ?: TenantContextBridge.currentTenant()?.value())

    private fun productionStoreOnCurrentThread(): IEventStore = productionStoreFor(TenantContextBridge.currentTenant()?.value())

    private fun productionStoreFor(namespace: String?): IEventStore = eventStoreResolver.resolve(namespace)
        ?.takeIf { namespace == null || it.namespace == namespace }
        ?: throw IllegalStateException("A Chronicle event store is unavailable for the tenant namespace '${namespace ?: "default"}'.")
}
