// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

/** Why a request may not run in the rehearsal it asked for. A refused request is answered with 403, never run in production. */
public enum class RehearsalRefusal {
    /** The rehearsal header was sent more than once or does not hold a valid rehearsal name. */
    Malformed,

    /** The application does not declare the rehearsal. */
    Undeclared,

    /** Behind AuthProxy, the request asked for a rehearsal that AuthProxy did not select. */
    NotProven,

    /** The application lock for rehearsal switching is closed. */
    SwitchingNotAllowed,

    /** The switching policy does not let the caller select the rehearsal. */
    NotPermitted
}
