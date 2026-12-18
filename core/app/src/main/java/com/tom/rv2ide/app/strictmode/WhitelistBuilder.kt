/*
 *  This file is part of AndroidIDE-ACS.
 *
 *  AndroidIDE-ACS is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE-ACS is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidIDE-ACS.  If not, see <https://www.gnu.org/licenses/>.
 *
 *  Ported from CodeOnTheGo (appdevforall/CodeOnTheGo):
 *  app/src/main/java/org/appdevforall/codeonthego/app/strictmode/WhitelistBuilder.kt
 */

package com.tom.rv2ide.app.strictmode

import android.os.strictmode.Violation
import com.google.common.collect.ImmutableList

@DslMarker
private annotation class WhitelistBuilderDsl

@DslMarker
private annotation class WhitelistRuleBuilderDsl

@WhitelistRuleBuilderDsl
class RuleBuilder {
  private var violationType: Class<out Violation>? = null
  private var matcher: StackMatcher? = null
  private var decision: WhitelistEngine.Decision = WhitelistEngine.Decision.Crash

  /**
   * Sets the violation type to match.
   *
   * @param type The violation type to match.
   */
  fun ofType(type: Class<out Violation>) {
    violationType = type
  }

  /**
   * Sets the violation type to match.
   *
   * @param T The violation type to match.
   */
  inline fun <reified T : Violation> ofType() = ofType(T::class.java)

  /**
   * Matches the given adjacent frames.
   *
   * @param matchers The matchers to use.
   */
  fun matchAdjacentFrames(vararg matchers: FrameMatcher) {
    matcher = StackMatcher.Adjacent(matchers.toList())
  }

  /**
   * Matches the given frames in order.
   *
   * @param matchers The matchers to use.
   */
  fun matchFramesInOrder(vararg matchers: FrameMatcher) {
    matcher = StackMatcher.InOrder(matchers.toList())
  }

  /**
   * Matches the given adjacent groups of frames in order.
   *
   * @param groups The groups to match.
   */
  fun matchAdjacentFramesInOrder(groups: List<List<FrameMatcher>>) {
    matcher = StackMatcher.AdjacentInOrder(groups)
  }

  /**
   * Allows the violation and sets the reason for allowing the violation.
   *
   * @param reason The reason for allowing the violation.
   */
  fun allow(reason: String) = decision(WhitelistEngine.Decision.Allow(reason))

  /**
   * Sets the decision to take when the violation is matched.
   *
   * @param decision The decision to take.
   */
  fun decision(decision: WhitelistEngine.Decision) {
    this.decision = decision
  }

  // ---- Build ----

  fun build(): WhitelistEngine.Rule {
    val type = requireNotNull(violationType) { "Violation type must be specified" }

    val matcher = requireNotNull(matcher) { "Stack matcher must be specified" }

    matcher.checkPreconditions()

    return WhitelistEngine.Rule(
        type = type,
        matcher = matcher,
        decision = decision,
    )
  }
}

@WhitelistBuilderDsl
class WhitelistBuilder {
  private val rules = mutableListOf<WhitelistEngine.Rule>()

  /**
   * Adds a whitelist rule.
   *
   * @param block The rule builder block.
   */
  fun rule(block: RuleBuilder.() -> Unit) {
    rules += RuleBuilder().apply(block).build()
  }

  /**
   * Build the whitelist.
   */
  fun build(): List<WhitelistEngine.Rule> = ImmutableList.copyOf(rules)
}

/**
 * Builds a whitelist of strict mode violations.
 *
 * @param block The builder block.
 */
fun buildStrictModeWhitelist(
    block: WhitelistBuilder.() -> Unit
): List<WhitelistEngine.Rule> = WhitelistBuilder().apply(block).build()
