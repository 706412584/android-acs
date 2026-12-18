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

/*
 * Ported from CodeOnTheGo (org.appdevforall.codeonthego.testing.common).
 * GPL-3.0; see docs/cogo-port/07b-engineering-practices.md §4.3.1.
 */

package com.tom.rv2ide.testing.common

import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * A [TestRule] which only runs the tests in a CI environment.
 */
class CIOnlyTestRule(
  var isEnabled: Boolean = true,
) : TestRule {
  override fun apply(
    base: Statement,
    description: Description?,
  ): Statement {
    if (!isEnabled) {
      return base
    }

    return object : Statement() {
      override fun evaluate() {
        if (isCi()) {
          base.evaluate()
        }
      }
    }
  }

  private fun isCi() = System.getenv("CI").toBoolean()
}
