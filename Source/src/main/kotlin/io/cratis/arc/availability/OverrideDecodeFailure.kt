// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

/** Why availability overrides could not be decoded. Overrides that cannot be decoded are dropped and logged. */
public enum class OverrideDecodeFailure {
    /** The value is not `v1.<16 lowercase hex>.<canonical base64url>`, or sets bits beyond the entries. */
    Malformed,

    /** The value is encoded with another version than `v1`. */
    UnsupportedEncoding,

    /** The value is encoded against another manifest version than the application's. */
    ManifestVersionMismatch,

    /** An entry carries the reserved value `11`. */
    UnassignedSwitchValue
}
