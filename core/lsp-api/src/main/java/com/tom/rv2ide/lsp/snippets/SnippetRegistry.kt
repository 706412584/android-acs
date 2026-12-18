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

package com.tom.rv2ide.lsp.snippets

import java.util.concurrent.ConcurrentHashMap

/**
 * 插件贡献的补全片段（01 P1 `SnippetExtension`）。
 *
 * <p>按 `pluginId` 分组、`(language, scope)` 索引；`JavaSnippetRepository` /
 * `XmlSnippetRepository` 读取内置片段时合并这里的内容。`scope` 用 [ISnippetScope.filename]
 * 归一化形式（小写、`_`→`-`，如 `global`、`top-level`、`layout-tag`）。
 */
object SnippetRegistry {

  private data class Key(val language: String, val scope: String)

  private val plugins = ConcurrentHashMap<String, ConcurrentHashMap<Key, List<ISnippet>>>()

  @JvmStatic
  fun normalizeLanguage(language: String): String =
      when (val normalized = language.trim().lowercase()) {
        "kt" -> "kotlin"
        else -> normalized
      }

  @JvmStatic
  fun normalizeScope(scope: String): String =
      scope.trim().lowercase().replace('_', '-').removePrefix("scope-")

  /** 注册（替换）[pluginId] 在 `(language, scope)` 下的片段。 */
  @JvmStatic
  fun registerPluginSnippets(
      pluginId: String,
      language: String,
      scope: String,
      snippets: List<ISnippet>,
  ) {
    if (snippets.isEmpty()) return
    val key = Key(normalizeLanguage(language), normalizeScope(scope))
    plugins.computeIfAbsent(pluginId) { ConcurrentHashMap() }[key] = snippets
  }

  /** 移除 [pluginId] 的全部片段（禁用/卸载时）。 */
  @JvmStatic
  fun unregisterPluginSnippets(pluginId: String) {
    plugins.remove(pluginId)
  }

  /** 所有插件在 `(language, scope)` 下贡献的片段（按注册顺序遍历插件）。 */
  @JvmStatic
  fun pluginSnippets(
      language: String,
      scope: String,
  ): List<ISnippet> {
    if (plugins.isEmpty()) return emptyList()
    val key = Key(normalizeLanguage(language), normalizeScope(scope))
    val result = ArrayList<ISnippet>()
    for (byKey in plugins.values) {
      byKey[key]?.let { result.addAll(it) }
    }
    return result
  }

  @JvmStatic
  fun clear() {
    plugins.clear()
  }
}
