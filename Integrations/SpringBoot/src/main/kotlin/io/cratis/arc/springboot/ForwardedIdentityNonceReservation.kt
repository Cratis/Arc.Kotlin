// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

/** The outcome of reserving a signed forwarded identity v2 nonce. */
public enum class ForwardedIdentityNonceReservation {
    /** The nonce was not seen before and is now reserved; the request may proceed. */
    RESERVED,

    /** The nonce was reserved before; the request is a replay. */
    REPLAYED,

    /** The store could not decide, for example because it is unavailable or full; the request is refused. */
    UNAVAILABLE
}
