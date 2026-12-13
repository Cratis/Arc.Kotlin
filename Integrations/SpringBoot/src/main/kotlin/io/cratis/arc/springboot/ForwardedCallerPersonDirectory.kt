// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

/**
 * Maps the account key of a verified signed forwarded identity v2 browser session to the persisted person the product
 * knows, which becomes the identity of the request.
 *
 * The account key is the exact realm [issuer] and the canonical lowercase UUID [subject]. Return the person only for an
 * existing persisted mapping and `null` otherwise; never provision a person or infer authorization from forwarded
 * headers. A session without a person gets no identity. Signed forwarded identity v2 requires exactly one directory.
 */
public fun interface ForwardedCallerPersonDirectory {
    /** The persisted person for the account key ([issuer], [subject]), or `null` when there is none. */
    public fun find(issuer: String, subject: String): String?
}
