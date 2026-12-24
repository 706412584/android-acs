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
package com.tom.rv2ide.templates.manager

import com.tom.rv2ide.templates.cgt.catalog.TemplateInstaller
import com.tom.rv2ide.templates.cgt.catalog.TemplatePackageVerifier

/** 模板集合名净化与冲突重命名建议（06 阶段 2，纯逻辑便于单测）。 */
internal object TemplateCollectionNaming {
  const val MAX_SUGGESTION_ATTEMPTS = 50

  /**
   * 把用户/文件名转成可安装的集合基名；剥离 `.cgt` 与路径，拒绝空名、非法字符和保留名 `core`。
   */
  fun normalize(rawName: String): String? {
    val trimmed = rawName.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed.contains('/') || trimmed.contains('\\')) return null
    if (trimmed == "." || trimmed == "..") return null
    if (trimmed.any { it.isISOControl() }) return null
    val base = TemplatePackageVerifier.sanitizeBaseName(trimmed) ?: return null
    if (base == "." || base == "..") return null
    if (base.equals(TemplateInstaller.RESERVED_BASE_NAME, ignoreCase = true)) return null
    return base
  }

  fun isValid(rawName: String): Boolean = normalize(rawName) != null

  /**
   * 在 [baseName] 已被占用时依次尝试 `baseName-2`、`baseName-3`…；括号/空格不在允许字符集内，
   * 因此不用 CoGo 的 `"name (2)"` 形式。最多探测 [maxAttempts] 个候选（含原名），避免病态目录。
   */
  suspend fun suggestUniqueBaseName(
    baseName: String,
    maxAttempts: Int = MAX_SUGGESTION_ATTEMPTS,
    isTaken: suspend (String) -> Boolean,
  ): String {
    if (!isTaken(baseName)) return baseName
    var candidate = baseName
    for (suffix in 2..maxAttempts.coerceAtLeast(2)) {
      candidate = "$baseName-$suffix"
      if (!isTaken(candidate)) return candidate
    }
    return candidate
  }
}
