// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

/** Two rehearsals declared with the same name, without regard to case. */
public class DuplicateRehearsal(name: RehearsalName) : IllegalStateException(
    "The rehearsal '$name' is declared more than once. Rehearsal names are unique without regard to case."
)
