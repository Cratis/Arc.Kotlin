// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals.readmodels

import io.cratis.fundamentals.concepts.ConceptAs
import java.lang.reflect.ParameterizedType
import java.math.BigDecimal
import java.math.BigInteger
import java.util.UUID

/**
 * Turns the canonical keys Chronicle records for removed read model instances into key values.
 *
 * Chronicle records the key of a removed instance as invariant text: a UUID in its lowercase form, a number in its
 * invariant form and a string as it is.
 */
public object ReadModelOverlayKeys {
    /** The marker, and version, Chronicle starts the canonical encoding of a composite key with. */
    public const val COMPOSITE_KEY_PREFIX: String = "~k1:"

    /**
     * Whether [key] is the canonical encoding of a composite key.
     *
     * Chronicle keeps the same encoding with the instance, so a removed instance with a composite key is matched on that
     * encoding, never on its parts.
     */
    @JvmStatic
    public fun isCompositeKey(key: String): Boolean = key.startsWith(COMPOSITE_KEY_PREFIX)

    /**
     * Parses a canonical key into a value of [type], the type of a key member, possibly a concept.
     *
     * @return The value, or `null` when the key does not parse into the type.
     */
    @JvmStatic
    public fun parse(key: String, type: Class<*>): Any? {
        if (ConceptAs::class.java.isAssignableFrom(type)) {
            val valueType = conceptValueType(type) ?: return null
            val value = parsePrimitive(key, valueType) ?: return null
            return type.constructors.firstOrNull { constructor ->
                constructor.parameterCount == 1 && boxed(constructor.parameterTypes[0]).isAssignableFrom(boxed(valueType))
            }?.let { constructor -> runCatching { constructor.newInstance(value) }.getOrNull() }
        }
        return parsePrimitive(key, type)
    }

    private fun parsePrimitive(key: String, type: Class<*>): Any? = when (boxed(type)) {
        String::class.java -> key
        UUID::class.java -> runCatching { UUID.fromString(key) }.getOrNull()?.takeIf { it.toString().equals(key, ignoreCase = true) }
        Int::class.javaObjectType -> key.toIntOrNull()
        Long::class.javaObjectType -> key.toLongOrNull()
        Short::class.javaObjectType -> key.toShortOrNull()
        Byte::class.javaObjectType -> key.toByteOrNull()
        Double::class.javaObjectType -> key.toDoubleOrNull()
        Float::class.javaObjectType -> key.toFloatOrNull()
        Boolean::class.javaObjectType -> key.toBooleanStrictOrNull() ?: key.lowercase().toBooleanStrictOrNull()
        BigDecimal::class.java -> key.toBigDecimalOrNull()
        BigInteger::class.java -> key.toBigIntegerOrNull()
        else -> null
    }

    private fun conceptValueType(type: Class<*>): Class<*>? {
        var current: Class<*>? = type
        while (current != null && current != Any::class.java) {
            current.genericInterfaces.filterIsInstance<ParameterizedType>()
                .firstOrNull { ConceptAs::class.java.isAssignableFrom(it.rawType as Class<*>) }
                ?.let { return it.actualTypeArguments.single() as? Class<*> }
            current = current.superclass
        }
        return null
    }

    private fun boxed(type: Class<*>): Class<*> = if (type.isPrimitive) type.kotlin.javaObjectType else type
}
