// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

/**
 * Verifies a bearer token AuthProxy forwards together with a signed forwarded identity v2 envelope.
 *
 * The envelope binds the bearer to the hop through `x-cratis-forwarded-token-sha256`; it never replaces verifying the
 * bearer itself. Arc calls this once per request, with the [ForwardedBearerKind] it selected from the token (a token in
 * the PAT namespace `^[a-z0-9-]+_pat_` is a personal access token, anything else an OAuth access token), and builds the
 * caller only from the returned facts, after checking that their account key equals the envelope's. Without a
 * registered verifier, or when it returns `null` or throws, the request gets no identity.
 */
public fun interface ForwardedBearerVerifier {
    /**
     * Verifies the exact `Authorization` header value [authorization] (scheme included) as a [kind] credential, or
     * returns `null` when it does not verify.
     */
    public fun verify(kind: ForwardedBearerKind, authorization: String): VerifiedForwardedBearer?
}
