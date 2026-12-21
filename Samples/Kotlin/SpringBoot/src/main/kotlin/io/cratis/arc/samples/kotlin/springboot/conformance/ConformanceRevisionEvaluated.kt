// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.kotlin.springboot.conformance

/** The verdict recorded for one guarded emission. */
public data class ConformanceRevisionEvaluated(public val revision: Int, public val verdict: String)
