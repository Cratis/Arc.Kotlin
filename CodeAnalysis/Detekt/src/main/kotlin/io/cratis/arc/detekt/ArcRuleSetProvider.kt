// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.detekt

import dev.detekt.api.RuleSet
import dev.detekt.api.RuleSetId
import dev.detekt.api.RuleSetProvider

/** The detekt rule set of Cratis Arc, configured under `arc:` in the detekt configuration. */
class ArcRuleSetProvider : RuleSetProvider {
    override val ruleSetId = RuleSetId("arc")

    override fun instance(): RuleSet = RuleSet(ruleSetId, listOf(::WriteToReadModel))
}
