// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

/** The kind of bearer a [ForwardedBearerVerifier] is asked to verify. */
public enum class ForwardedBearerKind {
    /** A personal access token: a token in the PAT namespace, verified locally with its revocation and scope ceiling. */
    PERSONAL_ACCESS_TOKEN,

    /** An OAuth access token. */
    OAUTH
}
