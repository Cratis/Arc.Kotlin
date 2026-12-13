// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle

import io.cratis.arc.rehearsals.RehearsalCoroutineContext
import io.cratis.chronicle.observation.IObserverDeliveryScope
import io.cratis.chronicle.observation.ObserverDeliveryContext
import kotlin.coroutines.CoroutineContext

/**
 * Runs every reactor and reducer delivery in the rehearsal of the namespace its events come from, as Arc on .NET does with
 * its observer delivery scope: a reactor resolves the rehearsal's configuration, options and instances
 * (`RehearsalOptions.current()`, `RehearsalInstances.current()`), and Arc commands it executes append to the rehearsal's
 * event store, without wrapping its work in [RehearsalReactors.runIn]. Deliveries of production, and of branches of
 * production, run in production. An undeclared rehearsal still runs in its own rehearsal, with no preset.
 */
public class RehearsalObserverDeliveryScope(private val rehearsals: ChronicleRehearsals) : IObserverDeliveryScope {
    override fun enter(context: ObserverDeliveryContext): CoroutineContext =
        RehearsalCoroutineContext(rehearsals.contextOfNamespace(context.namespace))
}
