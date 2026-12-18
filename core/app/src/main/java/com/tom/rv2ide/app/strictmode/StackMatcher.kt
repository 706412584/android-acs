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
 *  app/src/main/java/org/appdevforall/codeonthego/app/strictmode/StackMatcher.kt
 */

package com.tom.rv2ide.app.strictmode

/**
 * A matcher for matching stack frames.
 *
 * @author Akash Yadav
 */
sealed interface StackMatcher {
  /**
   * Checks preconditions for the matcher.
   */
  fun checkPreconditions()

  /**
   * Whether the given [frames] match the matcher or not.
   */
  fun matches(frames: List<StackFrame>): Boolean

  /**
   * Match N frames adjacent and in order, anywhere in the stack.
   *
   * @property matchers The matchers to use.
   */
  class Adjacent(
      private val matchers: List<FrameMatcher>,
  ) : StackMatcher {
    override fun checkPreconditions() {
      check(matchers.size >= 2) { "Adjacent matcher requires at least 2 frame matchers" }
      check(matchers.distinctBy { System.identityHashCode(it) }.size == matchers.size) {
        "Adjacent matcher contains duplicate FrameMatcher instances"
      }
    }

    override fun matches(frames: List<StackFrame>): Boolean {
      if (frames.size < matchers.size) return false

      val maxStart = frames.size - matchers.size
      for (start in 0..maxStart) {
        var matched = true
        for (i in matchers.indices) {
          if (!matchers[i].matches(frames[start + i])) {
            matched = false
            break
          }
        }
        if (matched) return true
      }
      return false
    }
  }

  /**
   * Match N frames in order, but not necessarily adjacent.
   *
   * @property matchers The matchers to use.
   */
  class InOrder(
      private val matchers: List<FrameMatcher>,
  ) : StackMatcher {
    override fun checkPreconditions() {
      check(matchers.isNotEmpty()) { "InOrder matcher requires at least 1 frame matcher" }
      check(matchers.distinctBy { System.identityHashCode(it) }.size == matchers.size) {
        "InOrder matcher contains duplicate FrameMatcher instances"
      }
    }

    override fun matches(frames: List<StackFrame>): Boolean {
      var matcherIndex = 0

      for (frame in frames) {
        if (matchers[matcherIndex].matches(frame)) {
          matcherIndex++
          if (matcherIndex == matchers.size) {
            return true
          }
        }
      }
      return false
    }
  }

  /**
   * Match multiple adjacent groups, each group in order, groups themselves in order.
   *
   * @property groups The groups to match.
   */
  class AdjacentInOrder(
      private val groups: List<List<FrameMatcher>>,
  ) : StackMatcher {
    override fun checkPreconditions() {
      check(groups.size >= 2) { "AdjacentInOrder matcher requires at least 2 groups" }
      check(groups.all { it.isNotEmpty() }) { "AdjacentInOrder matcher contains empty group" }
      check(groups.flatten().size >= 2) {
        "AdjacentInOrder matcher must contain at least 2 frame matchers total"
      }
      check(groups.any { it.size >= 2 }) {
        "AdjacentInOrder matcher must contain at least one adjacent group"
      }
    }

    override fun matches(frames: List<StackFrame>): Boolean {
      var frameIndex = 0

      for (group in groups) {
        var foundGroup = false

        val maxStart = frames.size - group.size
        while (frameIndex <= maxStart) {
          var matched = true
          for (i in group.indices) {
            if (!group[i].matches(frames[frameIndex + i])) {
              matched = false
              break
            }
          }

          if (matched) {
            frameIndex += group.size
            foundGroup = true
            break
          }

          frameIndex++
        }

        if (!foundGroup) return false
      }

      return true
    }
  }
}
