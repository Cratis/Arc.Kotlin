// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import java.util.Collections

/**
 * The facts a [ForwardedBearerVerifier] established for a bearer token: the account key it belongs to (the realm
 * [issuer] and the person's [subject]), the persisted [person] the account maps to, the non-secret [credentialId], the
 * verified [scopes] ceiling and the [tenant] the credential is bound to, if any.
 */
public class VerifiedForwardedBearer @JvmOverloads constructor(
    /** The kind of credential that was verified. */
    public val kind: ForwardedBearerKind,
    /** The realm issuer of the account key. */
    public val issuer: String,
    /** The subject of the account key. */
    public val subject: String,
    /** The persisted person the account maps to; the caller's identity. */
    public val person: String,
    /** The non-secret identifier of the verified credential record. */
    public val credentialId: String,
    scopes: Set<String> = emptySet(),
    /** The tenant the credential is bound to, if any. */
    public val tenant: String? = null
) {
    /** The verified scope ceiling; an empty set grants no scope. */
    public val scopes: Set<String> = Collections.unmodifiableSet(LinkedHashSet(scopes))

    init {
        require(issuer.isNotEmpty() && subject.isNotEmpty() && person.isNotEmpty() && credentialId.isNotEmpty()) {
            "A verified bearer requires an issuer, a subject, a person and a credential identifier."
        }
    }
}
