// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals

/** Why a request may not run in the rehearsal it asked for. A refused request is answered with 403, never run in production. */
public enum class RehearsalRefusal(
    /** The value a refused request carries in its 403 body (`{"refusal": "..."}`) and an audit record carries. */
    public val wireName: String
) {
    /** The rehearsal header was sent more than once or does not hold a valid rehearsal name; such a name can never be declared. */
    Malformed("undeclared"),

    /** The application does not declare the rehearsal. */
    Undeclared("undeclared"),

    /** Behind AuthProxy, the request asked for a rehearsal that AuthProxy did not select under its proof. */
    NotProven("not-proven"),

    /** The application lock for rehearsal switching is closed. */
    SwitchingNotAllowed("switching-not-allowed"),

    /** The caller does not satisfy the rehearsal's policy, or the rehearsal declares no access at all. */
    NotPermitted("forbidden"),

    /** The rehearsal is not available to the caller: it holds none of the audiences the rehearsal is available for. */
    NotAvailable("not-available")
}
