// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

/** What the application declares about availability, apart from what its sources say. */
public class AvailabilityDefinition @JvmOverloads constructor(
    /** The audiences the application knows, by name, with a description. */
    public val audiences: Map<String, String> = emptyMap(),
    /** Reusable gates, used with `availableWith(name)`. */
    public val blocks: Map<String, AvailabilityExpression> = emptyMap(),
    /** Gates for every part whose package is or starts with the namespace. */
    public val scopes: Map<String, AvailabilityExpression> = emptyMap(),
    /** Gates by the fully qualified name of a command or query. */
    public val parts: Map<String, List<AvailabilityExpression>> = emptyMap(),
    /** Named conditions decided in code. */
    public val conditions: Map<String, NamedAvailabilityCondition> = emptyMap(),
    /** Providers of further context values by name, for conditions that read `name.path`. */
    public val values: Map<String, suspend (Map<String, Any?>) -> Any?> = emptyMap()
)

/** Turns availability on. Without it, everything is available and nothing is decided. */
public class AvailabilityOptions @JvmOverloads constructor(
    public val definition: AvailabilityDefinition = AvailabilityDefinition(),
    /** Who holds which audience; usually also an [AvailabilityChangeSource] so open observers decide again. */
    public val audienceSource: AudienceSource? = null,
    public val suspensionSource: SuspensionSource? = null
)
