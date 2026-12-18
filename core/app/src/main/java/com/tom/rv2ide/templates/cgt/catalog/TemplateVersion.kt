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

package com.tom.rv2ide.templates.cgt.catalog

/**
 * 模板版本号比较（06 阶段 3 的「更新」判定）。
 *
 * 规则刻意简单：按 `.` 分段，每段取前导数字（非数字段视为 0）；缺失的段视为 0。
 * 例如 `1.10 > 1.9`、`1.0 == 1.0.0`、`2 > 1.9.9`。
 */
object TemplateVersion {

  @JvmStatic
  fun compare(a: String?, b: String?): Int {
    val left = segments(a)
    val right = segments(b)
    val size = maxOf(left.size, right.size)
    for (i in 0 until size) {
      val diff = (left.getOrNull(i) ?: 0L) - (right.getOrNull(i) ?: 0L)
      if (diff != 0L) return if (diff < 0) -1 else 1
    }
    return 0
  }

  /** 远端 [remote] 是否比已安装的 [installed] 更新。 */
  @JvmStatic
  fun isUpdateAvailable(
      installed: String?,
      remote: String?,
  ): Boolean = !remote.isNullOrBlank() && compare(remote, installed) > 0

  private fun segments(version: String?): List<Long> {
    val text = version?.trim().orEmpty()
    if (text.isEmpty()) return emptyList()
    return text.split('.').map { part ->
      val digits = part.takeWhile { it.isDigit() }
      digits.toLongOrNull() ?: 0L
    }
  }
}
