// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

/**
 * Reserves the nonce of a signed forwarded identity v2 envelope so that each envelope is accepted once.
 *
 * Arc selects no store by default: register exactly one bean, or opt in to the single-process
 * [ProcessLocalForwardedIdentityNonceStore] with `cratis.arc.forwarded-identity.v2.process-local-nonce-store`. A store
 * shared by several replicas must reserve `(aud, kid, nonce)` atomically, keep the reservation through `timestamp + 60`
 * seconds inclusive, survive restarts, and answer [ForwardedIdentityNonceReservation.UNAVAILABLE] (or throw) when it
 * cannot decide, so the request is refused rather than accepted. Never fall back to a local store on an outage.
 */
public fun interface ForwardedIdentityNonceStore {
    /**
     * Reserves the [nonce] of the envelope signed with key [kid] for audience [aud] at [timestamp] (Unix seconds),
     * where [now] is the verifier's current Unix time in seconds.
     */
    public fun reserve(aud: String, kid: String, nonce: String, timestamp: Long, now: Long): ForwardedIdentityNonceReservation
}
