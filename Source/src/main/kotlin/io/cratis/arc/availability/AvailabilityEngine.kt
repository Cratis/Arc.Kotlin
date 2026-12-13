// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

/** What an expression decides. Only [Available] opens a gate: unknown denies exactly as unavailable does. */
public enum class AvailabilityOutcome { Available, Unavailable, Unknown }

/** Why a part is refused. */
public object AvailabilityReasons {
    /** The gates of the part, or of a level above it, are closed. */
    public const val NOT_AVAILABLE: String = "NotAvailable"

    /** An operator suspended the part, or a level above it. */
    public const val SUSPENDED: String = "Suspended"
}

/** The decision could not be made: a source or a value provider failed, or blocks refer to each other. It is never a denial. */
public class AvailabilityFailure(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** What an audience provider returns when the audiences cannot be decided: every `for` and `not` is unknown. */
public object UndecidedAudiences

/** What a value provider returns when the value is absent. */
public object AbsentValue

/** The kind of part: a command, or a read model query. */
public enum class AvailabilityPartKind(public val wireName: String) { Command("command"), ReadModel("readModel") }

/** A command or a query, with the gates down its path (outermost first). */
public data class AvailabilityPart(
    public val name: String,
    public val kind: AvailabilityPartKind,
    public val module: String = "",
    public val feature: String = "",
    public val slice: String = "",
    public val gates: List<AvailabilityExpression> = emptyList(),
    /** The type that declares a query, so suspending it suspends its queries. */
    public val owner: String? = null
) {
    /** The path of the part: its module, feature and slice that are not empty, then its name, joined with `/`. */
    public val path: String get() = partPath(module, feature, slice, name)

    /** The path of the owner of the part. */
    public val ownerPath: String? get() = owner?.let { partPath(module, feature, slice, it) }
}

/** The path of a part: its module, feature and slice that are not empty, then its full name, joined with `/`. */
public fun partPath(module: String, feature: String, slice: String, name: String): String =
    (listOf(module, feature, slice).filter(String::isNotEmpty) + name).joinToString("/")

/** Whether a suspended [path] covers a part: equal, a whole-segment prefix, or the full name of the part. */
public fun covers(path: String, partPath: String, name: String): Boolean =
    partPath == path || partPath.startsWith("$path/") || name == path

/** A named condition that is decided in code. */
public fun interface NamedAvailabilityCondition {
    /** Decides the condition; [read] reads a context value by path, or returns [AbsentValue]. */
    public suspend fun evaluate(read: suspend (String) -> Any?): AvailabilityOutcome
}

/** What a decision reads. */
public class AvailabilityEnvironment @JvmOverloads constructor(
    /** Values that always come from the server (`tenant`, `identity`, `arguments`); nothing a provider says replaces them. */
    public val ambient: Map<String, Any?> = emptyMap(),
    /** The audience names held, [UndecidedAudiences], or throws when they cannot be read. */
    public val audiences: (suspend () -> Any?)? = null,
    /** Providers of further context values by name; each returns the value or [AbsentValue], or throws. */
    public val values: Map<String, suspend (Map<String, Any?>) -> Any?> = emptyMap(),
    public val blocks: Map<String, AvailabilityExpression> = emptyMap(),
    public val conditions: Map<String, NamedAvailabilityCondition> = emptyMap(),
    public val suspended: List<String> = emptyList()
)

/** What was decided, and the causes of a closed gate (for logs; never sent to the caller). */
public class AvailabilityDecision(
    public val isAvailable: Boolean,
    public val isSuspended: Boolean = false,
    public val causes: List<String> = emptyList()
) {
    /** `null` when available; `Suspended`; or `NotAvailable` for an unavailable or unknown decision. */
    public val reason: String?
        get() = when {
            isAvailable -> null
            isSuspended -> AvailabilityReasons.SUSPENDED
            else -> AvailabilityReasons.NOT_AVAILABLE
        }
}

/** Decides a [part]: a suspension first, before any gate; then every gate down the path must hold. */
public suspend fun decideAvailability(part: AvailabilityPart, environment: AvailabilityEnvironment): AvailabilityDecision {
    if (isSuspendedBy(part, environment.suspended)) return AvailabilityDecision(isAvailable = false, isSuspended = true)
    val (outcome, causes) = AvailabilityEvaluation(environment).all(part.gates, emptyList())
    return AvailabilityDecision(outcome == AvailabilityOutcome.Available, causes = if (outcome == AvailabilityOutcome.Available) emptyList() else causes)
}

/** Whether every one of the [gates] holds over [environment]; an undecided gate does not hold. Suspensions do not apply. */
internal suspend fun gatesHold(gates: List<AvailabilityExpression>, environment: AvailabilityEnvironment): Boolean {
    val (outcome, _) = AvailabilityEvaluation(environment).all(gates, emptyList())
    return outcome == AvailabilityOutcome.Available
}

/** Whether any of the [suspended] paths covers [part] or its owner. */
internal fun isSuspendedBy(part: AvailabilityPart, suspended: Collection<String>): Boolean = suspended.any { path ->
    covers(path, part.path, part.name) || (part.owner != null && covers(path, part.ownerPath!!, part.owner))
}

private fun bool(holds: Boolean) = if (holds) AvailabilityOutcome.Available else AvailabilityOutcome.Unavailable

private fun isNumber(value: Any?) = value is Number

private fun equalValues(a: Any?, b: Any?): Boolean = when {
    isNumber(a) && isNumber(b) -> (a as Number).toDouble() == (b as Number).toDouble()
    a == null || b == null -> a == b
    else -> a.javaClass == b.javaClass && a == b
}

private fun order(a: Any?, b: Any?, holds: (Int) -> Boolean): AvailabilityOutcome = when {
    isNumber(a) && isNumber(b) -> bool(holds((a as Number).toDouble().compareTo((b as Number).toDouble())))
    a is String && b is String -> bool(holds(a.compareTo(b)))
    // A value that cannot be ordered against the operand cannot open the gate.
    else -> AvailabilityOutcome.Unknown
}

private fun compare(operator: ComparisonOperator, value: Any?, operands: List<Any?>): AvailabilityOutcome {
    if (operator == ComparisonOperator.IsTrue) return bool(value == true)
    val needsOperand = operator != ComparisonOperator.In && operator != ComparisonOperator.NotIn
    if (needsOperand && operands.isEmpty()) return AvailabilityOutcome.Unknown
    val first = operands.firstOrNull()
    return when (operator) {
        ComparisonOperator.Equal -> bool(equalValues(value, first))
        ComparisonOperator.NotEqual -> bool(!equalValues(value, first))
        ComparisonOperator.In -> bool(operands.any { equalValues(value, it) })
        ComparisonOperator.NotIn -> bool(operands.none { equalValues(value, it) })
        ComparisonOperator.GreaterThan -> order(value, first) { it > 0 }
        ComparisonOperator.GreaterThanOrEqual -> order(value, first) { it >= 0 }
        ComparisonOperator.LessThan -> order(value, first) { it < 0 }
        ComparisonOperator.LessThanOrEqual -> order(value, first) { it <= 0 }
        ComparisonOperator.IsTrue -> bool(value == true)
    }
}

private fun describe(condition: AvailabilityCondition): String = when (condition) {
    is AvailabilityCondition.Compare ->
        if (condition.operator == ComparisonOperator.IsTrue) condition.path
        else "${condition.path} ${condition.operator.wireName} ${condition.operands.joinToString(", ")}"
    is AvailabilityCondition.Named -> condition.name
    is AvailabilityCondition.AllOf -> "all(${condition.items.joinToString(", ", transform = ::describe)})"
    is AvailabilityCondition.AnyOf -> "any(${condition.items.joinToString(", ", transform = ::describe)})"
}

private fun navigate(value: Any?, segments: List<String>): Any? {
    var current = value
    for (segment in segments) {
        if (current !is Map<*, *>) return AbsentValue
        val exact = current.entries.firstOrNull { it.key == segment }
            ?: current.entries.firstOrNull { (it.key as? String)?.equals(segment, ignoreCase = true) == true }
            ?: return AbsentValue
        current = exact.value
    }
    return if (current == null && segments.isNotEmpty()) AbsentValue else current
}

private typealias Result = Pair<AvailabilityOutcome, List<String>>

private class AvailabilityEvaluation(private val environment: AvailabilityEnvironment) {
    private var held: Any? = null
    private var heldRead = false
    private val values = HashMap<String, Any?>()

    private suspend fun audiences(): Set<String>? {
        if (!heldRead) {
            held = environment.audiences?.invoke() ?: if (environment.audiences == null) emptySet<String>() else UndecidedAudiences
            heldRead = true
        }
        val names = held
        return if (names === UndecidedAudiences) null else (names as Iterable<*>).map(Any?::toString).toSet()
    }

    suspend fun read(path: String): Any? {
        val trimmed = path.removePrefix("\$context.")
        val segments = trimmed.split('.')
        val head = segments.first()
        val rest = segments.drop(1)
        val ambient = environment.ambient
        val value: Any? = when {
            ambient.containsKey(head) -> ambient[head]
            values.containsKey(head) -> values[head]
            environment.values.containsKey(head) -> {
                val read = try {
                    environment.values.getValue(head)(ambient)
                } catch (error: AvailabilityFailure) {
                    throw error
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (error: Exception) {
                    throw AvailabilityFailure("The context value '$head' could not be read", error)
                }
                val stored = read ?: AbsentValue
                values[head] = stored
                stored
            }
            else -> return AbsentValue
        }
        return if (value === AbsentValue) AbsentValue else navigate(value, rest)
    }

    suspend fun eval(expression: AvailabilityExpression, chain: List<String>): Result = when (expression) {
        is AvailabilityExpression.For -> audience(expression.audience, "for", true)
        is AvailabilityExpression.Not -> audience(expression.audience, "not", false)
        is AvailabilityExpression.When -> {
            val outcome = condition(expression.condition)
            outcome to if (outcome == AvailabilityOutcome.Available) emptyList() else listOf("when ${describe(expression.condition)}")
        }
        is AvailabilityExpression.With -> {
            if (expression.block in chain) throw AvailabilityFailure("Blocks refer to each other: " + (chain + expression.block).joinToString(" -> "))
            val gate = environment.blocks[expression.block]
            if (gate == null) AvailabilityOutcome.Unknown to listOf("with ${expression.block}") else eval(gate, chain + expression.block)
        }
        is AvailabilityExpression.All -> all(expression.items, chain)
        is AvailabilityExpression.Any -> any(expression.items, chain)
    }

    private suspend fun audience(name: String, kind: String, holds: Boolean): Result {
        val cause = "$kind $name"
        val set = audiences() ?: return AvailabilityOutcome.Unknown to listOf(cause)
        return if ((name in set) == holds) AvailabilityOutcome.Available to emptyList() else AvailabilityOutcome.Unavailable to listOf(cause)
    }

    // Unavailable as soon as one is, otherwise unknown when any is. An empty `all` holds.
    suspend fun all(items: List<AvailabilityExpression>, chain: List<String>): Result {
        var outcome = AvailabilityOutcome.Available
        val causes = ArrayList<String>()
        for (item in items) {
            val (result, itemCauses) = eval(item, chain)
            if (result == AvailabilityOutcome.Unavailable) return result to itemCauses
            if (result == AvailabilityOutcome.Unknown) { outcome = AvailabilityOutcome.Unknown; causes += itemCauses }
        }
        return outcome to causes
    }

    // Available as soon as one is, otherwise unknown when any is. An empty `any` holds nothing.
    private suspend fun any(items: List<AvailabilityExpression>, chain: List<String>): Result {
        var outcome = AvailabilityOutcome.Unavailable
        val causes = ArrayList<String>()
        for (item in items) {
            val (result, itemCauses) = eval(item, chain)
            if (result == AvailabilityOutcome.Available) return result to emptyList()
            if (result == AvailabilityOutcome.Unknown) outcome = AvailabilityOutcome.Unknown
            causes += itemCauses
        }
        return outcome to causes
    }

    private suspend fun condition(condition: AvailabilityCondition): AvailabilityOutcome = when (condition) {
        is AvailabilityCondition.AllOf -> group(condition.items, AvailabilityOutcome.Unavailable, AvailabilityOutcome.Available)
        is AvailabilityCondition.AnyOf -> group(condition.items, AvailabilityOutcome.Available, AvailabilityOutcome.Unavailable)
        is AvailabilityCondition.Compare -> {
            val value = read(condition.path)
            if (value === AbsentValue) AvailabilityOutcome.Unknown else compare(condition.operator, value, condition.operands)
        }
        is AvailabilityCondition.Named -> {
            val named = environment.conditions[condition.name]
            if (named == null) AvailabilityOutcome.Unknown else try {
                named.evaluate(::read)
            } catch (error: AvailabilityFailure) {
                throw error
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                throw AvailabilityFailure("The condition '${condition.name}' failed", error)
            }
        }
    }

    private suspend fun group(items: List<AvailabilityCondition>, stop: AvailabilityOutcome, start: AvailabilityOutcome): AvailabilityOutcome {
        var outcome = start
        for (item in items) {
            val result = condition(item)
            if (result == stop) return stop
            if (result == AvailabilityOutcome.Unknown) outcome = AvailabilityOutcome.Unknown
        }
        return outcome
    }
}
