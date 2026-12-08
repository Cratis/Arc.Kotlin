// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/** A document that is not a version 1 availability manifest. */
public class AvailabilityManifestException(message: String) : IllegalArgumentException(message)

/** What a manifest decision reads; everything is optional. */
public class AvailabilityManifestContext @JvmOverloads constructor(
    public val tenant: String? = null,
    public val user: String? = null,
    public val audiences: List<String> = emptyList(),
    public val suspended: List<String> = emptyList(),
    public val values: Map<String, Any?> = emptyMap(),
    public val arguments: Any? = null
)

/** The outcome of deciding a part of a manifest: available, and the reason when it is not. */
public data class AvailabilityManifestDecision(public val available: Boolean, public val reason: String?)

/** The availability manifest file, format `cratis-availability-manifest` version 1, shared by every Arc implementation. */
public class AvailabilityManifest private constructor(
    public val origin: String,
    public val blocks: Map<String, AvailabilityExpression>,
    public val parts: List<AvailabilityPart>
) {
    /** Decides the part `name`. A part the manifest does not list is available. */
    public suspend fun decide(name: String, context: AvailabilityManifestContext = AvailabilityManifestContext()): AvailabilityManifestDecision {
        val part = parts.firstOrNull { it.name == name } ?: return AvailabilityManifestDecision(true, null)
        val ambient = HashMap<String, Any?>(context.values)
        ambient["tenant"] = context.tenant
        ambient["identity"] = mapOf("user" to context.user, "isSystem" to false)
        if (context.arguments != null) ambient["arguments"] = context.arguments
        val held = context.audiences
        val decision = decideAvailability(
            part,
            AvailabilityEnvironment(ambient = ambient, audiences = { held }, blocks = blocks, suspended = context.suspended)
        )
        return AvailabilityManifestDecision(decision.isAvailable, decision.reason)
    }

    public companion object {
        private val mapper: JsonMapper = JsonMapper.builder().build()
        private val lists = listOf("audiences", "blocks", "conditions", "contextValues", "scopes", "parts", "suspendable")

        /** Reads a manifest from JSON text and checks its shape. Throws [AvailabilityManifestException]. */
        @JvmStatic
        public fun decode(json: String): AvailabilityManifest {
            val root = try {
                mapper.readTree(json)
            } catch (error: Exception) {
                throw AvailabilityManifestException("The manifest is not JSON.")
            }
            return decode(root)
        }

        /** Reads a manifest from a parsed document and checks its shape. */
        @JvmStatic
        public fun decode(root: JsonNode): AvailabilityManifest {
            if (!root.isObject || root.path("format").asString("") != "cratis-availability-manifest" || root.path("version").asInt(0) != 1) {
                throw AvailabilityManifestException("This is not a version 1 availability manifest.")
            }
            if (!root.path("origin").isString) throw AvailabilityManifestException("The manifest has no origin.")
            for (key in lists) if (!root.path(key).isArray) throw AvailabilityManifestException("The manifest has no $key.")
            val blocks = items(root.path("blocks")).associate { it.path("name").asString() to expression(it.path("gate")) }
            val parts = items(root.path("parts")).map { entry ->
                AvailabilityPart(
                    entry.path("name").asString(),
                    if (entry.path("kind").asString() == "command") AvailabilityPartKind.Command else AvailabilityPartKind.ReadModel,
                    entry.path("module").asString(""),
                    entry.path("feature").asString(""),
                    entry.path("slice").asString(""),
                    items(entry.path("gates")).map(::expression)
                )
            }
            return AvailabilityManifest(root.path("origin").asString(), blocks, parts)
        }

        private fun items(node: JsonNode): List<JsonNode> = node.iterator().asSequence().toList()

        private fun expression(node: JsonNode): AvailabilityExpression = when (val kind = node.path("kind").asString("")) {
            "for" -> AvailabilityExpression.For(node.path("audience").asString())
            "not" -> AvailabilityExpression.Not(node.path("audience").asString())
            "with" -> AvailabilityExpression.With(node.path("block").asString())
            "when" -> AvailabilityExpression.When(condition(node.path("condition")))
            "all" -> AvailabilityExpression.All(items(node.path("items")).map(::expression))
            "any" -> AvailabilityExpression.Any(items(node.path("items")).map(::expression))
            else -> throw AvailabilityManifestException("Unknown gate '$kind'.")
        }

        private fun condition(node: JsonNode): AvailabilityCondition = when (val kind = node.path("kind").asString("")) {
            "compare" -> AvailabilityCondition.Compare(
                node.path("path").asString(),
                ComparisonOperator.fromWire(node.path("operator").asString("")) ?: throw AvailabilityManifestException("Unknown operator."),
                items(node.path("operands")).map(::operand)
            )
            "named" -> AvailabilityCondition.Named(node.path("name").asString())
            "all" -> AvailabilityCondition.AllOf(items(node.path("items")).map(::condition))
            "any" -> AvailabilityCondition.AnyOf(items(node.path("items")).map(::condition))
            else -> throw AvailabilityManifestException("Unknown condition '$kind'.")
        }

        internal fun operand(node: JsonNode): Any? = when {
            node.isNull -> null
            node.isBoolean -> node.asBoolean()
            node.isNumber -> node.numberValue()
            else -> node.asString()
        }

        /** Converts a parsed JSON object into the plain map a decision reads; anything else is empty. */
        @JvmStatic
        public fun plainObject(node: JsonNode): Map<String, Any?> =
            if (node.isObject) node.properties().associate { it.key to plain(it.value) } else emptyMap()

        /** Converts a parsed JSON value into the plain maps, lists and scalars a decision reads. */
        @JvmStatic
        public fun plain(node: JsonNode): Any? = when {
            node.isObject -> node.properties().associate { it.key to plain(it.value) }
            node.isArray -> items(node).map(::plain)
            else -> operand(node)
        }
    }
}
