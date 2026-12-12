// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

/** An audience the application declares, and where: `definition` for the availability definition, `gate` for a gate that names it. */
public data class AvailabilityAudienceModel(public val name: String, public val description: String, public val source: String)
