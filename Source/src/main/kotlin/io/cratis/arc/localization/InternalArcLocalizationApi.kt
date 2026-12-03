// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.localization

/** Marks the localization bridge used by Arc host modules, not applications. */
@RequiresOptIn(message = "This localization hook is internal to Arc host integrations.")
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.FUNCTION)
public annotation class InternalArcLocalizationApi
