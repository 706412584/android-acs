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
 *  app/src/main/java/org/appdevforall/codeonthego/app/strictmode/ViolationDispatcher.kt
 */

package com.tom.rv2ide.app.strictmode

import android.os.strictmode.Violation as StrictModeViolation
import androidx.annotation.Keep

typealias StackFrame = StackTraceElement

/**
 * Violation dispatcher is responsible for handling violations in threads and the VM.
 *
 * @author Akash Yadav
 */
object ViolationDispatcher {
  /**
   * Violation types.
   */
  @Keep
  enum class ViolationType {
    /**
     * Violation in a thread.
     */
    THREAD,

    /**
     * Violation in the VM.
     */
    VM,
  }

  /**
   * A strict mode violation.
   */
  data class Violation(
      val violation: StrictModeViolation,
      val type: ViolationType,
  ) {
    /**
     * The stack frames of the violation.
     */
    val frames: List<StackFrame>
      get() = violation.stackTrace.toList()
  }

  /**
   * Called when a violation is detected in a thread.
   *
   * @param violation The violation that was detected.
   */
  fun onThreadViolation(violation: StrictModeViolation) = dispatch(violation, ViolationType.THREAD)

  /**
   * Called when a violation is detected in the VM.
   *
   * @param violation The violation that was detected.
   */
  fun onVmViolation(violation: StrictModeViolation) = dispatch(violation, ViolationType.VM)

  private fun dispatch(
      violation: StrictModeViolation,
      type: ViolationType,
  ) {
    val wrappedViolation = Violation(violation, type)
    when (val decision = WhitelistEngine.evaluate(wrappedViolation)) {
      is WhitelistEngine.Decision.Allow -> ViolationHandler.allow(wrappedViolation, decision.reason)
      WhitelistEngine.Decision.Log -> ViolationHandler.log(wrappedViolation)
      WhitelistEngine.Decision.Crash -> ViolationHandler.crash(wrappedViolation)
    }
  }
}
