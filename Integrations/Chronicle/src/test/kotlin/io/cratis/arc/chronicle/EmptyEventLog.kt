// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle

import io.cratis.chronicle.eventSequences.EventSequenceNumber
import io.cratis.chronicle.eventSequences.IEventLog
import io.mockk.coEvery
import io.mockk.mockk

internal fun emptyEventLog(): IEventLog = mockk<IEventLog>().also { log ->
    coEvery { log.getTailSequenceNumber(any()) } returns EventSequenceNumber.unavailable
}
