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
 *  app/src/main/java/org/appdevforall/codeonthego/app/strictmode/ViolationHandler.kt
 */

package com.tom.rv2ide.app.strictmode

import com.tom.rv2ide.tasks.runOnUiThread
import org.slf4j.LoggerFactory

/**
 * A violation handler for strict mode.
 *
 * @author Akash Yadav
 */
object ViolationHandler {
  private val logger = LoggerFactory.getLogger(ViolationHandler::class.java)

  private const val ALLOW_VIOLATION_MESSAGE = "StrictMode violation '{}' allowed because: {}"
  private const val WARN_VIOLATION_MESSAGE = "StrictMode violation detected"

  /**
   * Allow the violation.
   *
   * @param violation The violation that was detected.
   */
  fun allow(
      violation: ViolationDispatcher.Violation,
      reason: String,
  ) {
    logger.info(ALLOW_VIOLATION_MESSAGE, violation.violation.javaClass.simpleName, reason)
  }

  /**
   * Log the violation.
   *
   * @param violation The violation that was detected.
   */
  fun log(violation: ViolationDispatcher.Violation) {
    logger.warn(WARN_VIOLATION_MESSAGE, violation.violation)
  }

  /**
   * Crash the app (throw an exception on the main thread).
   *
   * @param violation The violation that was detected.
   */
  fun crash(violation: ViolationDispatcher.Violation) {
    runOnUiThread { throw RuntimeException(WARN_VIOLATION_MESSAGE, violation.violation) }
  }
}
