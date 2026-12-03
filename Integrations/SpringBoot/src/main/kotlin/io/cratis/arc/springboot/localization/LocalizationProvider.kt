// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot.localization

/** Ordered request providers, tried after an applicable stream handshake hint. */
public enum class LocalizationProvider {
    /** Standard quality-weighted HTTP preferences. */
    AcceptLanguage,

    /** A single decoded `ui-culture` query parameter. */
    QueryString,

    /** The `.AspNetCore.Culture` cookie. Enables private, non-storeable responses. */
    Cookie
}
