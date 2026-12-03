// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import io.cratis.arc.springboot.localization.LanguagePreferences
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.MediaType

internal fun HttpServletRequest.acceptsSse(): Boolean = getHeaders("Accept").asSequence().any { line ->
    line.split(',').any { item ->
        val type = runCatching { MediaType.parseMediaType(item.trim()) }.getOrNull()
        type?.type == "text" && type.subtype == "event-stream" &&
            (type.getParameter("q")?.let { LanguagePreferences.quality("q=$it") > 0 } ?: true)
    }
}
