// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

/** Gates a command, or the read model that declares queries, to the audiences given: holding any one of them opens it. */
@MustBeDocumented
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
@Repeatable
public annotation class AvailableFor(public vararg val audiences: String)

/** Gates a command or read model to those who do not hold the audience. */
@MustBeDocumented
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
@Repeatable
public annotation class AvailableNot(public val audience: String)

/** Gates a command or read model on a named block of the availability definition. */
@MustBeDocumented
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
@Repeatable
public annotation class AvailableWith(public val block: String)

/** The gates a class declares with [AvailableFor], [AvailableNot] and [AvailableWith]; stacked declarations all have to hold. */
public fun availabilityGatesOf(type: Class<*>): List<AvailabilityExpression> =
    type.getAnnotationsByType(AvailableFor::class.java).map { AvailabilityExpression.availableFor(*it.audiences) } +
        type.getAnnotationsByType(AvailableNot::class.java).map { AvailabilityExpression.availableNot(it.audience) } +
        type.getAnnotationsByType(AvailableWith::class.java).map { AvailabilityExpression.availableWith(it.block) }
