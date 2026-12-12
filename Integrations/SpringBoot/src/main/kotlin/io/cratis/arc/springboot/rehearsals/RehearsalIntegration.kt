// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot.rehearsals

/** An integration whose configuration a rehearsal may give its own: its [name] and the configuration [section] it reads. */
public data class RehearsalIntegration(public val name: String, public val section: String)
