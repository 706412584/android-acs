/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.lsp.java.providers.snippet

import com.tom.rv2ide.lsp.snippets.ISnippet
import com.tom.rv2ide.lsp.snippets.SnippetParser
import com.tom.rv2ide.lsp.snippets.SnippetRegistry

/**
 * Repository to store various snippets for Java.
 *
 * @author Akash Yadav
 */
object JavaSnippetRepository {

  @Volatile private var builtIn: Map<JavaSnippetScope, List<ISnippet>> = emptyMap()

  /**
   * 内置片段 + 插件贡献（01 P1，`SnippetRegistry` 按 `scope.filename` 合并；插件禁用/卸载后
   * 立即消失，无需重启）。
   */
  val snippets: Map<JavaSnippetScope, List<ISnippet>>
    get() {
      val result = LinkedHashMap<JavaSnippetScope, List<ISnippet>>()
      for (scope in JavaSnippetScope.values()) {
        val base = builtIn[scope].orEmpty()
        val plugin = SnippetRegistry.pluginSnippets("java", scope.filename)
        if (base.isNotEmpty() || plugin.isNotEmpty()) {
          result[scope] = if (plugin.isEmpty()) base else base + plugin
        }
      }
      return result
    }

  fun init() {
    builtIn = SnippetParser.parse("java", JavaSnippetScope.values())
  }
}
