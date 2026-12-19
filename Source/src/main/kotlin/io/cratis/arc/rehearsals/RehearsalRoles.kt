// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

import io.cratis.arc.authorization.ArcPrincipal

/** Whether [principal] holds one of the deprecated rehearsal [roles]; no roles adds no requirement. */
internal fun holdsAnyRole(principal: ArcPrincipal, roles: List<String>): Boolean = roles.isEmpty() || roles.any(principal::isInRole)
