// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.javaspringboot.conformance;

/** The handler response from {@link RecordConformanceNote}. */
public record ConformanceNoteEcho(String label, String note) {}
