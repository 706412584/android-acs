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
package com.tom.rv2ide.editor.language

import com.tom.rv2ide.editor.decoration.DecoratedPlainTextAnalyzeManager
import io.github.rosemoe.sora.lang.EmptyLanguage
import io.github.rosemoe.sora.lang.analysis.AnalyzeManager

/**
 * 无语法高亮文件（Markdown / 纯文本等）的语言：保留 `EmptyLanguage` 的其它行为，
 * 仅把分析管理器换成 [DecoratedPlainTextAnalyzeManager]，让插件
 * `EditorDecorationProvider` 在这些文件上也能着色（例如 Markdown 标题）。
 */
class DecoratedPlainTextLanguage : EmptyLanguage() {

  private val analyzeManager = DecoratedPlainTextAnalyzeManager()

  override fun getAnalyzeManager(): AnalyzeManager = analyzeManager

  override fun destroy() {
    analyzeManager.destroy()
    super.destroy()
  }
}
