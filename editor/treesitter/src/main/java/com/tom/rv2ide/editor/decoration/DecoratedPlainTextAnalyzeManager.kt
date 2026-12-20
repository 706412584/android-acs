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
package com.tom.rv2ide.editor.decoration

import io.github.rosemoe.sora.lang.styling.Styles
import io.github.rosemoe.sora.lang.util.BaseAnalyzeManager
import io.github.rosemoe.sora.text.CharPosition

/**
 * 无语法高亮文件的 [BaseAnalyzeManager]：设置 [DecoratedPlainTextSpans] 作为 spans 提供者。
 *
 * <p>与 `PlainTextAnalyzeManager` 的差别只在 spans 实现——后者返回 `EmptyReader`，
 * 不会调用 [EditorDecorationProvider]；本类仍保持同样的「非空 Styles」语义，
 * 以免影响 LSP-only 语言对补全前置检查（`StylesUtils.checkNoCompletion`）的依赖。
 */
class DecoratedPlainTextAnalyzeManager : BaseAnalyzeManager() {

  override fun insert(
      start: CharPosition,
      end: CharPosition,
      insertedContent: CharSequence,
  ) {}

  override fun delete(
      start: CharPosition,
      end: CharPosition,
      deletedContent: CharSequence,
  ) {}

  override fun rerun() {
    val receiver = receiver ?: return
    val ref = contentRef
    if (ref != null) {
      receiver.setStyles(this, Styles(DecoratedPlainTextSpans(ref.reference)))
    } else {
      receiver.setStyles(this, null)
    }
  }
}
