// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.rehearsals.readmodels

/** Thrown when a layer of a read model overlay names neither a rehearsal nor a branch. */
public class ReadModelOverlayLayerIsEmpty :
    IllegalArgumentException("A layer of a read model overlay belongs to a rehearsal, a branch, or both; production is not a layer.")
