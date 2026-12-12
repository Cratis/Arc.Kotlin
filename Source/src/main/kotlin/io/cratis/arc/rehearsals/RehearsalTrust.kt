// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

/** Why a request's rehearsal context is trusted. */
public enum class RehearsalTrust {
    /** Production without overrides: nothing had to be trusted. */
    Default,

    /** The request was proven to come through AuthProxy, which selected the rehearsal and confirmed the permission. */
    Proof,

    /** A Development host accepts the headers as sent. */
    Development,

    /** The application lock and the switching policy allowed the caller. */
    Policy,

    /** Work started in a rehearsal by the application itself, such as a reactor handling an event of the rehearsal. */
    Scope
}
