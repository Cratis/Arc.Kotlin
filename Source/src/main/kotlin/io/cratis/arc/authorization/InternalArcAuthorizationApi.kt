// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.authorization

/** Marks authorization helpers shared with Arc host integrations, not applications. */
@RequiresOptIn(message = "This helper is internal to Arc host integrations.")
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS)
public annotation class InternalArcAuthorizationApi
