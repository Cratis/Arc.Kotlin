// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.kotlin.springboot.conformance

/** The handler response from [ApplyConformanceDefault]. */
public data class ConformanceDefaultEcho(
    public val label: String,
    public val channel: String
)
