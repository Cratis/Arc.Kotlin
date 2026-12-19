// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.javaspringboot.conformance;

import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;

/** The handler response from {@link ScheduleConformanceSlot}. */
public record ConformanceSlotEcho(String label, OffsetDateTime at, LocalDate day, Duration length) {}
