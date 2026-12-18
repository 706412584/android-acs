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
 *  app/src/main/java/org/appdevforall/codeonthego/app/strictmode/FrameMatcher.kt
 */

package com.tom.rv2ide.app.strictmode

/**
 * Matcher for a single stack frame.
 */
fun interface FrameMatcher {
  /**
   * Whether the given [frame] matches the matcher or not.
   *
   * @param frame The frame to match.
   * @return Whether the given [frame] matches the matcher or not.
   */
  fun matches(frame: StackFrame): Boolean

  companion object {
    // ---------- Class matchers ----------

    fun classEquals(name: String): FrameMatcher = FrameMatcher { it.className == name }

    fun classStartsWith(prefix: String): FrameMatcher = FrameMatcher { it.className.startsWith(prefix) }

    fun classContains(token: String): FrameMatcher = FrameMatcher { it.className.contains(token) }

    // ---------- Method matchers ----------

    fun methodEquals(name: String): FrameMatcher = FrameMatcher { it.methodName == name }

    fun methodStartsWith(prefix: String): FrameMatcher = FrameMatcher { it.methodName.startsWith(prefix) }

    fun methodContains(token: String): FrameMatcher = FrameMatcher { it.methodName.contains(token) }

    // ---------- Combined matchers ----------

    fun classAndMethod(
        className: String,
        methodName: String,
    ): FrameMatcher =
        FrameMatcher {
          it.className == className && it.methodName == methodName
        }

    fun classStartsWithAndMethod(
        classPrefix: String,
        methodName: String,
    ): FrameMatcher =
        FrameMatcher {
          it.className.startsWith(classPrefix) && it.methodName == methodName
        }

    // ---------- Composition helpers ----------

    fun anyOf(vararg matchers: FrameMatcher): FrameMatcher =
        FrameMatcher { frame -> matchers.any { it.matches(frame) } }

    fun allOf(vararg matchers: FrameMatcher): FrameMatcher =
        FrameMatcher { frame -> matchers.all { it.matches(frame) } }
  }
}
