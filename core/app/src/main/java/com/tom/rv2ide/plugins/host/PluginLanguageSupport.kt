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

import com.tom.rv2ide.editor.language.LspOnlyLanguageRegistry
import com.tom.rv2ide.editor.language.treesitter.TSLanguageRegistry
import com.tom.rv2ide.editor.language.treesitter.TreeSitterLanguage
import com.tom.rv2ide.eventbus.events.editor.PluginLanguagesChangedEvent
import com.tom.rv2ide.lsp.api.ILanguageServerRegistry
import java.io.File
import org.appdevforall.codeonthego.plugins.manager.language.PluginLanguageContribution
import org.greenrobot.eventbus.EventBus
import org.slf4j.LoggerFactory

/**
 * 01 P1/P2：插件 `LanguageExtension` 的语法与语言服务器支持。
 *
 * <p>语法（`definition.grammar`）走 tree-sitter 高亮；外部语言服务器（`definition.server`）
 * 走 [PluginExternalLanguageServer]（stdio LSP，复用宿主 `ProcessLanguageServer` 的懒启动、
 * 文档同步与诊断推送）。声明 server 需要 `system.commands` 权限，由
 * `PluginManager.isLanguageAllowed` 在收集贡献时门禁。
 *
 * <p>宿主已高亮的扩展名（[CLOSED_FILE_TYPES]）拒绝被插件认领；同一扩展名先到先得（已注册的
 * 宿主/其它插件不会被覆盖）。只有 server 没有 grammar 的扩展名登记到
 * [LspOnlyLanguageRegistry]，编辑器打开时挂 [com.tom.rv2ide.editor.language.LspOnlyLanguage]。
 *
 * <p>在 `PluginHostRuntime` 接线：`setLanguageContributionsListener` 与加载完成后调用
 * [refresh]，按当前启用的贡献列表增量安装/卸载；变化后发 [PluginLanguagesChangedEvent]
 * 让已打开的编辑器重建语言。
 */
object PluginLanguageSupport {

  private val log = LoggerFactory.getLogger(PluginLanguageSupport::class.java)

  /** 宿主自带语法/编辑器的扩展名：插件不得认领。 */
  private val CLOSED_FILE_TYPES =
      setOf(
          "java",
          "kt",
          "kts",
          "c",
          "h",
          "cc",
          "cpp",
          "cxx",
          "hpp",
          "log",
          "json",
          "xml",
          "gradle",
          "dart",
          "ts",
          "tsx",
          "js",
          "jsx",
          "mjs",
          "cjs",
      )

  private val lock = Any()

  private var installed: List<InstalledLanguage> = emptyList()

  internal data class InstalledLanguage(
      val contribution: PluginLanguageContribution,
      val fileTypes: Set<String>,
      val factories: Map<String, TreeSitterLanguage.Factory<*>>,
      val grammarName: String?,
      val serverId: String? = null,
      val serverOnlyTypes: Set<String> = emptySet(),
  )

  /**
   * 按当前启用的语言贡献列表同步注册表：移除不再启用的插件语法/服务器，安装新出现的。
   */
  @JvmStatic
  fun refresh(contributions: List<PluginLanguageContribution>) {
    var changed = false
    synchronized(lock) {
      val keep = installed.filter { it.contribution in contributions }
      val removed = installed.filterNot { it in keep }
      removed.forEach(::uninstall)

      val claimed = keep.flatMapTo(mutableSetOf()) { it.fileTypes }
      val added =
          contributions
              .filter { c -> keep.none { it.contribution == c } }
              .mapNotNull { install(it, claimed) }
      installed = keep + added
      changed = removed.isNotEmpty() || added.isNotEmpty()
    }
    if (changed) {
      EventBus.getDefault().post(PluginLanguagesChangedEvent())
    }
  }

  /** 卸载全部插件语言（测试/关闭时用）。 */
  @JvmStatic
  fun clear() {
    synchronized(lock) {
      installed.forEach(::uninstall)
      installed = emptyList()
    }
  }

  /** 当前某个扩展名对应的插件语言服务器 ID（诊断/测试用）。 */
  @JvmStatic
  fun serverIdForType(type: String): String? =
      synchronized(lock) {
        val key = type.lowercase()
        installed.firstOrNull { key in it.fileTypes }?.serverId
      }

  private fun install(
      contribution: PluginLanguageContribution,
      claimed: MutableSet<String>,
  ): InstalledLanguage? {
    val definition = contribution.definition
    val grammar = definition.grammar
    val server = definition.server?.takeIf { it.command.isNotEmpty() }
    if (grammar == null && server == null) return null

    val grammarLibrary: File? =
        grammar?.let { g ->
          val nativeDir = contribution.nativeLibraryDir
          if (nativeDir == null) {
            log.warn(
                "Plugin {} grammar '{}' has no native library directory; skipping",
                contribution.pluginId,
                g.name)
            null
          } else {
            val library = File(nativeDir, "libtree-sitter-${g.name}.so")
            if (!library.isFile) {
              log.warn(
                  "Plugin {} grammar library not found: {}",
                  contribution.pluginId,
                  library.absolutePath)
              null
            } else {
              library
            }
          }
        }
    if (grammarLibrary == null && server == null) return null

    val registry = TSLanguageRegistry.instance
    val fileTypes =
        definition.fileExtensions
            .map { it.lowercase() }
            .filter { type ->
              val refusal =
                  when {
                    type in CLOSED_FILE_TYPES -> "the IDE highlights it"
                    type in claimed -> "already claimed"
                    registry.hasLanguage(type) -> "already registered"
                    else -> null
                  }
              if (refusal != null) {
                log.warn(
                    "Plugin {} cannot claim '.{}' for {}: {}",
                    contribution.pluginId,
                    type,
                    definition.languageId,
                    refusal)
              }
              refusal == null
            }
            .toSet()
    if (fileTypes.isEmpty()) return null

    val serverId =
        server?.let {
          "plugin.${contribution.pluginId}.${definition.languageId}.${fileTypes.sorted().joinToString("+")}"
        }

    val factories = LinkedHashMap<String, TreeSitterLanguage.Factory<*>>()
    if (grammarLibrary != null && grammar != null) {
      for (type in fileTypes) {
        val factory =
            PluginTreeSitterLanguage.Factory(
                langType = type,
                grammarLibrary = grammarLibrary,
                grammarName = grammar.name,
                queriesAssets = contribution.assets,
                queriesDir = grammar.queriesAssetPath,
                serverId = serverId,
            )
        if (registry.registerIfNeeded(type, factory)) {
          factories[type] = factory
        }
      }
    }

    val serverOnlyTypes = if (serverId != null) fileTypes - factories.keys else emptySet()
    if (factories.isEmpty() && serverOnlyTypes.isEmpty()) {
      return null
    }

    var registeredServerId: String? = null
    var registeredServerOnly: Set<String> = emptySet()
    if (serverId != null && server != null) {
      val serverRegistry = ILanguageServerRegistry.getDefault()
      if (serverRegistry.getServer(serverId) == null) {
        serverRegistry.register(
            PluginExternalLanguageServer(serverId, definition.languageId, fileTypes, server))
      }
      registeredServerId = serverId
      registeredServerOnly = serverOnlyTypes.filter { LspOnlyLanguageRegistry.register(it, serverId) }.toSet()
      if (factories.isEmpty() && registeredServerOnly.isEmpty()) {
        if (serverRegistry.getServer(serverId) != null) serverRegistry.unregister(serverId)
        return null
      }
    }

    claimed += fileTypes
    if (factories.isNotEmpty()) {
      log.info(
          "Installed plugin grammar '{}' from plugin {} for {}",
          grammar?.name,
          contribution.pluginId,
          factories.keys)
    }
    if (registeredServerId != null) {
      log.info(
          "Registered plugin language server '{}' from plugin {} for {}",
          registeredServerId,
          contribution.pluginId,
          fileTypes)
    }
    return InstalledLanguage(
        contribution = contribution,
        fileTypes = fileTypes,
        factories = factories,
        grammarName = grammar?.name,
        serverId = registeredServerId,
        serverOnlyTypes = registeredServerOnly,
    )
  }

  private fun uninstall(language: InstalledLanguage) {
    val registry = TSLanguageRegistry.instance
    language.factories.forEach { (type, factory) ->
      registry.unregister(type, factory)
    }
    language.serverId?.let { serverId ->
      language.serverOnlyTypes.forEach { type -> LspOnlyLanguageRegistry.unregister(type, serverId) }
      val serverRegistry = ILanguageServerRegistry.getDefault()
      if (serverRegistry.getServer(serverId) != null) {
        serverRegistry.unregister(serverId)
      }
    }
    language.grammarName?.let { PluginGrammars.retire(it) }
    log.info(
        "Uninstalled plugin language '{}' from plugin {} for {}",
        language.contribution.definition.languageId,
        language.contribution.pluginId,
        language.fileTypes)
  }
}
