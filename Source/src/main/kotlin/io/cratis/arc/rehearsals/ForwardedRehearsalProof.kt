// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

/**
 * The rehearsal, overrides and override permission AuthProxy wrote for a request the host proved came through AuthProxy.
 *
 * Only a host that verified the request came through AuthProxy creates one; the values are then trusted as written.
 */
public data class ForwardedRehearsalProof @JvmOverloads constructor(
    /** The rehearsal AuthProxy selected, or `null` for production. */
    public val rehearsal: String? = null,
    /** The availability overrides AuthProxy forwarded, or `null` for none. */
    public val availabilityOverrides: String? = null,
    /** The override permission AuthProxy confirmed: `none`, `narrow` or `widen`. Anything else means `none`. */
    public val availabilityOverridePermission: String? = null
)
