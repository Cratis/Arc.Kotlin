// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springdata.jpa.overlays

/**
 * A read model instance a layer removed, as the column that identifies it and its value.
 *
 * @param column The column the instance is identified by: the key column, or [OverlaySql.COMPOSITE_KEY_COLUMN] for an
 *   instance with a composite key.
 * @param value The SQL literal of the value.
 */
public data class OverlayRemovedKey(val column: String, val value: String)
