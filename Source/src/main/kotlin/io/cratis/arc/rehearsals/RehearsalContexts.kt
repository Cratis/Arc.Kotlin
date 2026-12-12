// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

@file:JvmName("RehearsalContexts")

package io.cratis.arc.rehearsals

import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withContext

/** The rehearsal context of the current coroutine, or [RehearsalContext.PRODUCTION] when none was established. */
public suspend fun currentRehearsalContext(): RehearsalContext =
    coroutineContext[RehearsalCoroutineContext]?.rehearsal ?: RehearsalContext.PRODUCTION

/** The rehearsal the current coroutine runs in, or `null` for production. */
public suspend fun currentRehearsal(): RehearsalName? = currentRehearsalContext().name

/** Runs [block] in [context], for work the application starts in a rehearsal itself, such as handling an event of it. */
public suspend fun <T> withRehearsal(context: RehearsalContext, block: suspend CoroutineScope.() -> T): T =
    withContext(RehearsalCoroutineContext(context), block)
