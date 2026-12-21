// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.
@file:Suppress("DEPRECATION")

package io.cratis.arc.springboot

import io.cratis.arc.authorization.ArcPrincipal
import io.cratis.arc.rehearsals.RehearsalRoleEvidence
import io.cratis.arc.switching.AvailabilityOverridePermission
import jakarta.servlet.http.HttpServletRequest
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/** The startup warning for the deprecated `override-permission` and `override-roles` settings, which grant nothing. */
internal const val DEPRECATED_OVERRIDE_SETTINGS_WARNING: String =
    "Deprecated rehearsal override settings are ignored; declare overrides on the rehearsal instead"

/** Reported in addition when `override-permission` is not none, narrow or widen. The value is not repeated. */
internal const val UNREADABLE_OVERRIDE_PERMISSION: String = "The deprecated rehearsal override permission cannot be read and is ignored"

/**
 * What to report at startup about the deprecated override settings: one warning when `override-permission` is not `none`
 * (or cannot be read) or `override-roles` holds a role, and that a permission cannot be read. Neither changes a decision.
 */
internal fun deprecatedSwitchingSettingsReports(switching: ArcSwitchingProperties): List<String> {
    val unreadable = switching.isOverridePermissionUnreadable()
    val options = switching.toOptions()
    val deprecated = unreadable ||
        options.overridePermission != AvailabilityOverridePermission.None ||
        options.overrideRoles.any(String::isNotBlank)
    return when {
        !deprecated -> emptyList()
        unreadable -> listOf(DEPRECATED_OVERRIDE_SETTINGS_WARNING, UNREADABLE_OVERRIDE_PERMISSION)
        else -> listOf(DEPRECATED_OVERRIDE_SETTINGS_WARNING)
    }
}

/** The configured rehearsal roles, trimmed, blank entries dropped: the roles a principal is asked about. */
internal fun ArcSwitchingProperties.rehearsalRolesToResolve(): List<String> = rehearsalRoles.map(String::trim).filter(String::isNotEmpty)

/**
 * The deprecated rehearsal [roles] the caller of [request] holds, asked of the host separately from [principal]. No
 * rehearsal gate, tenant or override decision sees them; only the narrowing check for [principal] reads the evidence.
 * No roles set adds nothing.
 */
internal fun ArcPrincipalFactory.rehearsalRoleEvidence(
    request: HttpServletRequest,
    principal: ArcPrincipal,
    roles: List<String>
): CoroutineContext {
    if (roles.isEmpty()) return EmptyCoroutineContext
    val asked = create(request, roles)
    return RehearsalRoleEvidence(principal, roles.filter(asked::isInRole))
}
