/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidCodeStudio is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.ubuntuservice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LogBufferTest {

  @Test
  fun ringCapEvictsOldest() {
    val buffer = LogBuffer(3)
    buffer.addLine("a")
    buffer.addLine("b")
    buffer.addLine("c")
    buffer.addLine("d")
    assertEquals(listOf("b", "c", "d"), buffer.snapshot())
    assertEquals(listOf("c", "d"), buffer.tail(2))
    assertEquals(listOf("b", "c", "d"), buffer.tail(10))
    assertEquals(emptyList<String>(), buffer.tail(0))
    assertEquals(emptyList<String>(), buffer.tail(-1))
  }

  @Test
  fun defaultCapacityIsSixHundred() {
    val buffer = LogBuffer()
    for (i in 0 until 700) {
      buffer.addLine(i.toString())
    }
    val all = buffer.snapshot()
    assertEquals(LogBuffer.DEFAULT_CAPACITY, all.size)
    assertEquals(600, all.size)
    assertEquals("100", all.first())
    assertEquals("699", all.last())
  }

  @Test
  fun addTextSplitsLinesSafely() {
    val buffer = LogBuffer()
    buffer.addText("a\nb\nc\n")
    assertEquals(listOf("a", "b", "c"), buffer.snapshot())

    buffer.addText("d\r\ne\r")
    assertEquals(listOf("a", "b", "c", "d", "e"), buffer.snapshot())

    buffer.addText("x\n\ny")
    assertEquals(listOf("a", "b", "c", "d", "e", "x", "", "y"), buffer.snapshot())

    buffer.addText("")
    assertEquals(listOf("a", "b", "c", "d", "e", "x", "", "y"), buffer.snapshot())
  }

  @Test
  fun clearEmptiesBuffer() {
    val buffer = LogBuffer(2)
    buffer.addLine("one")
    buffer.addLine("two")
    buffer.clear()
    assertTrue(buffer.snapshot().isEmpty())
    assertTrue(buffer.tail(5).isEmpty())
  }

  @Test
  fun invalidCapacityRejected() {
    try {
      LogBuffer(0)
    } catch (_: IllegalArgumentException) {
      return
    }
    throw AssertionError("容量为 0 时应当抛出 IllegalArgumentException")
  }
}
