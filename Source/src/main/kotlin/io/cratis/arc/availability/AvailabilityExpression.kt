// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

/** The operators of a comparison in an availability condition. */
public enum class ComparisonOperator(public val wireName: String) {
    Equal("equal"),
    NotEqual("notEqual"),
    In("in"),
    NotIn("notIn"),
    GreaterThan("greaterThan"),
    GreaterThanOrEqual("greaterThanOrEqual"),
    LessThan("lessThan"),
    LessThanOrEqual("lessThanOrEqual"),
    IsTrue("isTrue");

    public companion object {
        /** The operator named as the availability manifest writes it, or `null` when unknown. */
        public fun fromWire(name: String): ComparisonOperator? = entries.firstOrNull { it.wireName == name }
    }
}

/** A condition over the context, as the availability manifest writes it. */
public sealed interface AvailabilityCondition {
    /** Compares the value at [path] (such as `arguments.vesselId`) with [operands]. */
    public data class Compare(
        public val path: String,
        public val operator: ComparisonOperator,
        public val operands: List<Any?> = emptyList()
    ) : AvailabilityCondition

    /** A condition decided in code and registered by [name]. */
    public data class Named(public val name: String) : AvailabilityCondition

    /** Every one of the [items] has to hold. */
    public data class AllOf(public val items: List<AvailabilityCondition>) : AvailabilityCondition

    /** At least one of the [items] has to hold. */
    public data class AnyOf(public val items: List<AvailabilityCondition>) : AvailabilityCondition
}

/** One gate, as the availability manifest writes it: audiences, conditions, named blocks and their combinations. */
public sealed interface AvailabilityExpression {
    /** Open to those who hold [audience]. */
    public data class For(public val audience: String) : AvailabilityExpression

    /** Open to those who do not hold [audience]. */
    public data class Not(public val audience: String) : AvailabilityExpression

    /** Open when the [condition] holds. */
    public data class When(public val condition: AvailabilityCondition) : AvailabilityExpression

    /** Open when the named block of the availability definition holds. */
    public data class With(public val block: String) : AvailabilityExpression

    /** Every one of the [items] has to hold. */
    public data class All(public val items: List<AvailabilityExpression>) : AvailabilityExpression

    /** At least one of the [items] has to hold. */
    public data class Any(public val items: List<AvailabilityExpression>) : AvailabilityExpression

    public companion object {
        /** Open to those who hold any of the [audiences]. */
        @JvmStatic
        public fun availableFor(vararg audiences: String): AvailabilityExpression =
            if (audiences.size == 1) For(audiences[0]) else Any(audiences.map(::For))

        /** Open to those who do not hold the [audience]. */
        @JvmStatic
        public fun availableNot(audience: String): AvailabilityExpression = Not(audience)

        /** Open when the named [block] holds. */
        @JvmStatic
        public fun availableWith(block: String): AvailabilityExpression = With(block)

        /** Open when the value at [path] satisfies [operator] against [operands]. */
        @JvmStatic
        public fun availableWhen(
            path: String,
            operator: ComparisonOperator,
            vararg operands: Any?
        ): AvailabilityExpression = When(AvailabilityCondition.Compare(path, operator, operands.toList()))

        /** Every one of the [items] has to hold. */
        @JvmStatic
        public fun allOf(vararg items: AvailabilityExpression): AvailabilityExpression = All(items.toList())

        /** At least one of the [items] has to hold. */
        @JvmStatic
        public fun anyOf(vararg items: AvailabilityExpression): AvailabilityExpression = Any(items.toList())
    }
}
