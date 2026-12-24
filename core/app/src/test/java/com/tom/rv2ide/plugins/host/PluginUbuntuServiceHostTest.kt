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
 */

package com.tom.rv2ide.plugins.host

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 命令输出尾部截断（64 KiB 上限）。 */
class PluginUbuntuServiceHostTest {
  @Test
  fun shortOutputIsKeptAsIs() {
    assertEquals("abc" to false, truncateOutputTail("abc", 10))
  }

  @Test
  fun longOutputKeepsTheTail() {
    assertEquals("def" to true, truncateOutputTail("abcdef", 3))
  }

  @Test
  fun defaultLimitIs64KiB() {
    val exact = "a".repeat(64 * 1024)
    assertEquals(exact to false, truncateOutputTail(exact))

    val over = "a".repeat(64 * 1024) + "z"
    val (text, truncated) = truncateOutputTail(over)
    assertTrue(truncated)
    assertEquals(64 * 1024, text.length)
    assertTrue(text.endsWith("z"))
    assertFalse(truncateOutputTail(exact).second)
  }
}
