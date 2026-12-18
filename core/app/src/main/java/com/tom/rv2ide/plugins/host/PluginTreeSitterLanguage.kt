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

import android.content.Context
import android.content.res.AssetManager
import com.tom.rv2ide.editor.language.newline.TSBracketsHandler
import com.tom.rv2ide.editor.language.newline.TSCStyleBracketsHandler
import com.tom.rv2ide.editor.language.treesitter.TreeSitterLanguage
import com.tom.rv2ide.editor.language.treesitter.TreeSitterLanguageSpec
import com.tom.rv2ide.editor.schemes.LanguageSpecProvider
import com.tom.rv2ide.editor.schemes.LocalCaptureSpecProvider.newLocalCaptureSpec
import com.tom.rv2ide.treesitter.TSLanguage
import com.tom.rv2ide.treesitter.TSLanguageCache
import io.github.rosemoe.sora.util.MyCharacter
import java.io.File
import java.util.IdentityHashMap
import org.slf4j.LoggerFactory

/**
 * 01 P1：插件语法（tree-sitter）驱动的 [TreeSitterLanguage]。
 *
 * <p>Ported from CodeOnTheGo `editor/.../PluginTreeSitterLanguage.kt` (GPL-3.0)，适配 ACS 的
 * `TreeSitterLanguage` / `LanguageSpecProvider` API（语法库按插件 APK 的 native 目录绝对路径加载，
 * 查询 `.scm` 从插件 AssetManager 读取）。
 */
class PluginTreeSitterLanguage(
    langType: String,
    spec: TreeSitterLanguageSpec,
    private val grammar: TSLanguage,
    private val serverId: String? = null,
) : TreeSitterLanguage(langType, grammar, spec) {

  /**
   * 01 P2：同一语言声明了外部语言服务器时，让语法高亮与 LSP 补全/诊断同时生效。
   */
  override val languageServer: com.tom.rv2ide.lsp.api.ILanguageServer?
    get() =
        serverId?.let { com.tom.rv2ide.lsp.api.ILanguageServerRegistry.getDefault().getServer(it) }

  private var destroyed = false

  override fun checkIsCompletionChar(c: Char): Boolean =
      MyCharacter.isJavaIdentifierPart(c) || c == '.'

  override fun createNewlineHandlers(): Array<TSBracketsHandler> =
      arrayOf(TSCStyleBracketsHandler(this))

  override fun destroy() {
    if (destroyed) return
    destroyed = true
    super.destroy()
    PluginGrammars.release(grammar)
  }

  class Factory(
      private val langType: String,
      private val grammarLibrary: File,
      private val grammarName: String,
      private val queriesAssets: AssetManager,
      private val queriesDir: String,
      private val serverId: String? = null,
  ) : TreeSitterLanguage.Factory<PluginTreeSitterLanguage> {
    override fun create(context: Context): PluginTreeSitterLanguage {
      val grammar = PluginGrammars.acquire(grammarLibrary, grammarName)
      val spec =
          try {
            LanguageSpecProvider.getLanguageSpec(
                queriesAssets,
                queriesDir,
                langType,
                grammar,
                newLocalCaptureSpec(langType),
            )
          } catch (e: Exception) {
            PluginGrammars.release(grammar)
            throw GrammarLoadException(
                "Invalid tree-sitter queries for $grammarName in '$queriesDir'", e)
          }
      return PluginTreeSitterLanguage(langType, spec, grammar, serverId)
    }
  }

  class GrammarLoadException(
      message: String,
      cause: Throwable? = null,
  ) : RuntimeException(message, cause)
}

/**
 * 插件 tree-sitter 语法库的加载/引用计数/卸载（适配 ACS 的 `TSLanguage.loadLanguage(path, name)`）。
 *
 * <p>宿主内置语法名（[HOST_GRAMMAR_NAMES]）拒绝被插件复用：`TSLanguageCache` 按语言名共享，
 * 插件若先以同名加载会顶替宿主语法，卸载时又会关掉宿主正在用的实例。
 */
object PluginGrammars {

  private val log = LoggerFactory.getLogger(PluginGrammars::class.java)

  internal val HOST_GRAMMAR_NAMES =
      setOf("java", "kotlin", "log", "json", "xml", "cpp", "dart", "typescript", "tsx")

  private val users = IdentityHashMap<TSLanguage, Int>()
  private val libraries = IdentityHashMap<TSLanguage, String>()
  private val retired = mutableSetOf<String>()

  @Synchronized
  fun acquire(
      library: File,
      name: String,
  ): TSLanguage {
    if (name in HOST_GRAMMAR_NAMES) {
      throw PluginTreeSitterLanguage.GrammarLoadException(
          "tree_sitter_$name is the IDE's own grammar; a plugin grammar cannot reuse its name")
    }
    val path = library.absolutePath
    TSLanguageCache.get(name)?.let { cached ->
      val owner = libraries[cached]
      if (owner == null) {
        throw PluginTreeSitterLanguage.GrammarLoadException(
            "tree_sitter_$name is already loaded by the IDE; a plugin grammar cannot reuse its name")
      }
      if (owner == path && name !in retired) {
        users[cached] = (users[cached] ?: 0) + 1
        return cached
      }
      throw PluginTreeSitterLanguage.GrammarLoadException(
          "tree_sitter_$name is already loaded from '$owner' and cannot be replaced while active")
    }
    val grammar =
        try {
          TSLanguage.loadLanguage(path, name)
        } catch (e: IllegalArgumentException) {
          throw PluginTreeSitterLanguage.GrammarLoadException(
              "Invalid tree-sitter grammar name '$name'", e)
        } ?: throw PluginTreeSitterLanguage.GrammarLoadException(
            "Unable to load tree_sitter_$name from $path")
    libraries[grammar] = path
    users[grammar] = 1
    log.info("Loaded plugin tree-sitter grammar '{}' from {}", name, path)
    return grammar
  }

  @Synchronized
  fun release(grammar: TSLanguage) {
    val remaining = (users[grammar] ?: return) - 1
    if (remaining > 0) {
      users[grammar] = remaining
      return
    }
    users.remove(grammar)
    if (grammar.name in retired) closeGrammar(grammar)
  }

  /** 卸载时标记语法名退役：无活跃实例则立即关闭，否则等最后一个编辑器释放后关闭。 */
  @Synchronized
  fun retire(name: String) {
    val active = users.keys.filter { it.name == name }
    if (active.isNotEmpty()) {
      retired += name
      return
    }
    TSLanguageCache.get(name)?.takeIf { it in libraries }?.let(::closeGrammar)
  }

  @Synchronized
  internal fun resetForTest() {
    libraries.keys.toList().forEach(::closeGrammar)
    libraries.clear()
    users.clear()
    retired.clear()
  }

  private fun closeGrammar(grammar: TSLanguage) {
    retired.remove(grammar.name)
    libraries.remove(grammar)
    users.remove(grammar)
    runCatching { grammar.close() }
        .onFailure { log.warn("Failed to close plugin grammar '{}'", grammar.name, it) }
  }
}
