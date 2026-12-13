// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

@file:JvmName("ReadModelOverlayScopes")

package io.cratis.arc.rehearsals.readmodels

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withContext

/** Runs [block] reading read models through [overlay], for instance those of a branch. */
public suspend fun <T> withReadModelOverlay(overlay: ReadModelOverlay, block: suspend CoroutineScope.() -> T): T =
    withContext(ReadModelOverlays.asContextElement(overlay), block)
