// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle.auditing

import io.cratis.chronicle.events.EventType

// The audit events Arc appends to the production event log, named and shaped as Arc on .NET appends them, so one audit
// trail reads the same whatever language a service is written in. Empty strings stand for absent values.

/** A rehearsal selection AuthProxy confirmed with the application. */
@EventType
public data class RehearsalSelectionConfirmed(val tenant: String, val rehearsal: String, val detail: String)

/** A rehearsal selection, or a request in a rehearsal, that was refused, with why (`not-available`, `forbidden`, ...). */
@EventType
public data class RehearsalSelectionRefused(val tenant: String, val rehearsal: String, val detail: String, val refusal: String = "")

/** A revalidation of a rehearsal selection that was refused, with why. */
@EventType
public data class RehearsalRevalidationRefused(val tenant: String, val rehearsal: String, val detail: String, val refusal: String = "")

/** A tenant selection that was confirmed. */
@EventType
public data class TenantSelectionConfirmed(val tenant: String, val rehearsal: String, val detail: String)

/** A tenant selection that was refused. */
@EventType
public data class TenantSelectionRefused(val tenant: String, val rehearsal: String, val detail: String)

/** A revalidation of a tenant selection that was refused. */
@EventType
public data class TenantRevalidationRefused(val tenant: String, val rehearsal: String, val detail: String)

/** A request accepted in a rehearsal, or with overrides, on a Development host or by the switching policy. */
@EventType
public data class NonDefaultContextAccepted(val tenant: String, val rehearsal: String, val detail: String)

/** A request that applied availability overrides. */
@EventType
public data class AvailabilityOverridesUsed(val tenant: String, val rehearsal: String, val detail: String)
