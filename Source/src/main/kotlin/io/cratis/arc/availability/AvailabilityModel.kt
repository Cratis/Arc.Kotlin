// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

/**
 * What `GET /.cratis/availability/model` reports: the overrides of the request as far as the caller may apply them, the
 * audiences the application declares, and the entries availability overrides are encoded against with their version.
 */
public data class AvailabilityModel(
    public val overrides: AvailabilityOverrides,
    public val audiences: List<AvailabilityAudienceModel>,
    public val manifestVersion: String,
    public val entries: List<String>
)
