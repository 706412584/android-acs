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

package com.tom.rv2ide.editor.language.treesitter

import com.tom.rv2ide.treesitter.TSLanguage
import com.tom.rv2ide.treesitter.TSQuery
import com.tom.rv2ide.treesitter.TSQueryError
import io.github.rosemoe.sora.editor.ts.TsLanguageSpec
import java.io.Closeable

/**
 * Extension of [TsLanguageSpec] for AndroidIDE.
 *
 * @author Akash Yadav
 */
class TreeSitterLanguageSpec
@JvmOverloads
constructor(val spec: TsLanguageSpec, indentsQueryScm: String = "") : Closeable {

  // <editor-fold desc="Proxy properties">
  val language: TSLanguage
    get() = spec.language

  // </editor-fold>

  val indentsQuery: TSQuery? =
      if (indentsQueryScm.isBlank()) {
        TSQuery.EMPTY
      } else {
        TSQuery.create(language, indentsQueryScm).let { if (it.canAccess()) it else null }
      }

  init {
    indentsQuery?.validateOrThrow(name = "indents")
  }

  override fun close() {
    indentsQuery?.close()
    // 不能关闭 spec.language：TSLanguage 由 TSLanguageCache 按语言名全局共享
    // （TSLanguage.loadLanguage 与各 TSLanguageXxx.getInstance() 都先查缓存，同名返回同一实例）。
    // 任一 TreeSitterLanguage 实例销毁时 close 会把共享对象的 native pointer 置 0 并从缓存
    // 移除，其它仍持有该对象的实例（以及紧接着 setEditorLanguage 的新实例）重建
    // TsAnalyzeWorker → TsTextDocument(languageSpec.language) 时，TSParser.setLanguage 在
    // native 收到空指针，抛 NullPointerException(language == nullptr) 崩溃。
    // 外部语法 .so 因此常驻进程（与 java/kotlin 等内置语法一致）；插件语法的释放由
    // PluginGrammars 引用计数在卸载时负责。
    spec.close()
  }
}

private fun TSQuery.validateOrThrow(name: String) {
  if (errorType != TSQueryError.None) {
    throw IllegalArgumentException(
        "query(name:$name) parsing failed: ${errorType.name} at text offset $errorOffset"
    )
  }
}
