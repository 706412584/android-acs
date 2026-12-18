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

import com.tom.rv2ide.lsp.snippets.DefaultSnippet
import com.tom.rv2ide.lsp.snippets.SnippetRegistry
import org.appdevforall.codeonthego.plugins.extensions.SnippetContribution
import org.appdevforall.codeonthego.plugins.manager.snippets.PluginSnippetManager
import org.slf4j.LoggerFactory

/**
 * 01 P1：把插件的 `SnippetExtension` 贡献同步到补全片段注册表（[SnippetRegistry]）。
 *
 * <p>`JavaSnippetRepository` / `XmlSnippetRepository` 在读取内置片段时合并
 * [SnippetRegistry]，因此插件注册/刷新/禁用/卸载后补全列表立即反映变化。
 * `PluginManager.setSnippetRefreshListener` 在禁用/卸载/启用时回调 [refreshPlugin]。
 */
object PluginSnippetBridge {

  private val log = LoggerFactory.getLogger(PluginSnippetBridge::class.java)

  /** 全量同步（插件加载完成 / 启用后调用）。 */
  @JvmStatic
  fun syncAll() {
    val all =
        runCatching { PluginSnippetManager.getInstance().getAllSnippets() }
            .onFailure { log.warn("Failed to read plugin snippets", it) }
            .getOrDefault(emptyMap())
    for ((pluginId, contributions) in all) {
      register(pluginId, contributions)
    }
  }

  /** 刷新单个插件：先移除旧片段，再读取最新贡献注册（禁用/卸载后贡献为空 → 仅移除）。 */
  @JvmStatic
  fun refreshPlugin(pluginId: String) {
    SnippetRegistry.unregisterPluginSnippets(pluginId)
    val contributions =
        runCatching { PluginSnippetManager.getInstance().refreshPlugin(pluginId) }
            .onFailure { log.warn("Failed to refresh snippets for plugin {}", pluginId, it) }
            .getOrDefault(emptyList())
    register(pluginId, contributions)
  }

  /** 把 [contributions] 按 `(language, scope)` 注册到 [SnippetRegistry]。 */
  @JvmStatic
  fun register(
      pluginId: String,
      contributions: List<SnippetContribution>,
  ) {
    if (contributions.isEmpty()) return
    val grouped =
        contributions.groupBy {
          SnippetRegistry.normalizeLanguage(it.language) to
              SnippetRegistry.normalizeScope(it.scope)
        }
    for ((key, group) in grouped) {
      val (language, scope) = key
      val snippets = group.map { DefaultSnippet(it.prefix, it.description, it.body.toTypedArray()) }
      SnippetRegistry.registerPluginSnippets(pluginId, language, scope, snippets)
      log.info(
          "Registered {} snippet(s) from plugin {} for {} / {}",
          snippets.size,
          pluginId,
          language,
          scope,
      )
    }
  }
}
