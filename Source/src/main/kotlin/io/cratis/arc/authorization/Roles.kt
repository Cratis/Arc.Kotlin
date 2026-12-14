// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.authorization

import kotlin.jvm.JvmRepeatable
import kotlin.reflect.KClass

/**
 * Requires the caller to belong to at least one of the specified roles, named by [value] or declared as [types].
 * The roles of one declaration are alternatives; repeated declarations must all pass.
 */
@MustBeDocumented
@JvmRepeatable(RolesContainer::class)
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
public annotation class Roles(vararg val value: String, val types: Array<KClass<out Role>> = [])
