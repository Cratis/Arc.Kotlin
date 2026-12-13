// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.auditing

/** One audited action: who did it, in which tenant and rehearsal, and what else is worth knowing about it. */
public data class AuditRecord @JvmOverloads constructor(
    public val action: AuditAction,
    /** The caller, or `null` when it is anonymous. */
    public val subject: String?,
    /** The tenant, or `null` when it is not known. */
    public val tenant: String?,
    /** The rehearsal, or `null` for production. Only a valid rehearsal name is ever recorded. */
    public val rehearsal: String?,
    /** More about the action, such as the trust or the override permission. */
    public val detail: String? = null,
    /** Why a selection or revalidation was refused, in its wire form such as `not-available` or `forbidden`; `null` otherwise. */
    public val refusal: String? = null
)
