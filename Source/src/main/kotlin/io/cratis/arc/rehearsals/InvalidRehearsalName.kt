// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

/** A rehearsal name that does not follow the naming rules or is reserved. */
public class InvalidRehearsalName(name: String?) : IllegalArgumentException(
    "'$name' is not a valid rehearsal name. A rehearsal name starts with a letter, holds only letters, digits and dashes, " +
        "is at most 32 characters long and is not 'Production' or 'Main'."
)
