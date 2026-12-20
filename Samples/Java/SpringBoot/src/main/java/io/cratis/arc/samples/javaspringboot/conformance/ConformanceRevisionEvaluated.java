// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.javaspringboot.conformance;

/** The verdict recorded for one guarded emission. */
public record ConformanceRevisionEvaluated(int revision, String verdict) {}
