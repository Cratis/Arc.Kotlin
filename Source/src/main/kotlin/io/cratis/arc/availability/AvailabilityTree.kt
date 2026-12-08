// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

/** A name that cannot be part of the availability tree. */
public class AvailabilityTreeException(message: String) : IllegalArgumentException(message)

private val reservedNames = setOf("isAvailable", "reason")
private val identifier = Regex("^[A-Za-z_\$][A-Za-z0-9_\$]*\$")

private fun quote(value: String) = "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'"
private fun key(name: String) = if (identifier.matches(name)) name else quote(name)

private fun add(root: MutableMap<String, Any>, segments: List<String>, name: String) {
    var level = root
    segments.forEachIndexed { index, segment ->
        val where = segments.take(index + 1).joinToString(".")
        if (segment in reservedNames) {
            throw AvailabilityTreeException("'$where' (for $name) cannot be part of the availability tree: '$segment' is a member of every node. Rename it.")
        }
        if (index == segments.lastIndex) {
            if (segment in level) throw AvailabilityTreeException("'$where' is both a part ($name) and the name of a module, feature or slice. Rename one.")
            level[segment] = name
            return
        }
        val child = level.getOrPut(segment) { LinkedHashMap<String, Any>() }
        if (child is String) throw AvailabilityTreeException("'$where' is both a part ($child) and the name of a module, feature or slice. Rename one.")
        @Suppress("UNCHECKED_CAST")
        level = child as MutableMap<String, Any>
    }
}

private fun write(level: Map<String, Any>, depth: Int): String {
    if (level.isEmpty()) return "{}"
    val indent = " ".repeat((depth + 1) * 4)
    val lines = level.keys.sorted().map { name ->
        val value = level.getValue(name)
        @Suppress("UNCHECKED_CAST")
        "$indent${key(name)}: ${if (value is String) quote(value) else write(value as Map<String, Any>, depth + 1)}"
    }
    return "{\n" + lines.joinToString(",\n") + "\n" + " ".repeat(depth * 4) + "}"
}

/**
 * The TypeScript module of the availability tree: the structure of the application as clients navigate it for what is
 * available. Modules, features, sub-features and slices are nested objects; each command and query is the full name the
 * server reports it by when it is not available. A client derives what is available at every level from the parts the
 * server lists, so it needs this structure to know which parts sit below which level.
 */
public fun renderAvailabilityTree(parts: List<AvailabilityPart>): String {
    val root = LinkedHashMap<String, Any>()
    for (part in parts) {
        val segments = listOf(part.module) + part.feature.split('.') + part.slice
        add(root, segments.filter(String::isNotEmpty) + part.name.substringAfterLast('.'), part.name)
    }
    return "/**\n * The structure of the application for availability: modules, features, sub-features and slices, with the\n" +
        " * commands and queries as the full names the server knows them by.\n * Pass it to `useAvailability` to navigate what is available.\n */\n" +
        "export const availability = ${write(root, 0)} as const;\n"
}
