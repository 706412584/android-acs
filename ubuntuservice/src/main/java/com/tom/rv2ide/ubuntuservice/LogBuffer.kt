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

/**
 * 线程安全的内存环形日志缓冲区，默认保留最近 600 行。
 *
 * 纯 Kotlin，不依赖 Android，可以在 JVM 上直接单测。
 */
class LogBuffer(private val capacity: Int = DEFAULT_CAPACITY) {

  companion object {
    const val DEFAULT_CAPACITY = 600
  }

  private val lines = ArrayDeque<String>()

  init {
    require(capacity > 0) { "日志缓冲区容量必须大于 0：$capacity" }
  }

  @Synchronized
  fun addLine(line: String) {
    addLineLocked(line)
  }

  /** 按行拆开写入；末尾的换行符不会产生额外空行。 */
  @Synchronized
  fun addText(text: String) {
    if (text.isEmpty()) {
      return
    }
    val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
    val parts = normalized.split('\n')
    val count = if (normalized.endsWith("\n")) parts.size - 1 else parts.size
    for (index in 0 until count) {
      addLineLocked(parts[index])
    }
  }

  @Synchronized
  fun snapshot(): List<String> = lines.toList()

  @Synchronized
  fun tail(n: Int): List<String> {
    if (n <= 0) {
      return emptyList()
    }
    if (n >= lines.size) {
      return lines.toList()
    }
    return lines.subList(lines.size - n, lines.size).toList()
  }

  @Synchronized
  fun clear() {
    lines.clear()
  }

  private fun addLineLocked(line: String) {
    if (lines.size >= capacity) {
      lines.removeFirst()
    }
    lines.addLast(line)
  }
}
