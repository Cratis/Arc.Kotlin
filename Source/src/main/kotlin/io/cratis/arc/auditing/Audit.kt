// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.auditing

/**
 * Records audited actions: confirmed and refused rehearsal selections, refused revalidations, requests accepted directly in
 * a rehearsal, and the use of availability overrides.
 *
 * The default writes structured logs to the `audit` category, plus an OpenTelemetry span event when OpenTelemetry is
 * present. A failure to record is logged and never fails the request.
 */
public fun interface Audit {
    /** Records [record]. */
    public fun record(record: AuditRecord)
}
