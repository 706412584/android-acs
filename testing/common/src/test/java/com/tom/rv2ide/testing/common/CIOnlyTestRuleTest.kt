/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.testing.common

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Verifies the gating semantics of [CIOnlyTestRule]: disabled rules always run, enabled rules run
 * only when the `CI` environment variable is truthy.
 */
class CIOnlyTestRuleTest {

  private val description =
    Description.createTestDescription(CIOnlyTestRuleTest::class.java, "sample")

  @Test
  fun disabledRuleAlwaysEvaluatesBase() {
    var evaluated = 0
    val rule = CIOnlyTestRule(isEnabled = false)
    rule.apply(statement { evaluated++ }, description).evaluate()
    assertEquals(1, evaluated)
  }

  @Test
  fun enabledRuleFollowsCiEnvironment() {
    var evaluated = 0
    val rule = CIOnlyTestRule(isEnabled = true)
    rule.apply(statement { evaluated++ }, description).evaluate()
    val expected = System.getenv("CI").toBoolean()
    assertEquals(if (expected) 1 else 0, evaluated)
  }

  private fun statement(block: () -> Unit) =
    object : Statement() {
      override fun evaluate() = block()
    }
}
