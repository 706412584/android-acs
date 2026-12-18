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
 *  app/src/androidTest/kotlin/org/appdevforall/codeonthego/app/strictmode/Utils.kt
 */

package com.tom.rv2ide.app.strictmode

import android.os.strictmode.Violation
import com.google.common.truth.Truth.assertThat

inline fun <reified T : Violation> createViolation(
    frames: List<StackFrame>,
    type: ViolationDispatcher.ViolationType = ViolationDispatcher.ViolationType.THREAD,
): ViolationDispatcher.Violation {
  val violation = T::class.java.getConstructor().newInstance()
  violation.stackTrace = frames.toTypedArray()

  return ViolationDispatcher.Violation(
      violation = violation,
      type = type,
  )
}

fun stackTraceElement(
    className: String,
    methodName: String,
    fileName: String = "$className.java",
    @Suppress("SameParameterValue") lineNumber: Int = 1,
) = StackTraceElement(className, methodName, fileName, lineNumber)

/**
 * Asserts that the violation of provided type is allowed by the [WhitelistEngine].
 *
 * @param frames The frames of the violation.
 */
inline fun <reified T : Violation> assertAllowed(vararg frames: StackFrame) {
  val violation = createViolation<T>(frames.toList())
  val decision = WhitelistEngine.evaluate(violation)
  assertThat(decision).isInstanceOf(WhitelistEngine.Decision.Allow::class.java)
}
