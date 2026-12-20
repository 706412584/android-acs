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

import io.github.rosemoe.sora.lang.styling.Span
import io.github.rosemoe.sora.lang.styling.SpanFactory
import io.github.rosemoe.sora.lang.styling.Spans
import io.github.rosemoe.sora.lang.styling.TextStyle
import io.github.rosemoe.sora.lang.styling.span.SpanConstColorResolver
import io.github.rosemoe.sora.lang.styling.span.SpanExtAttrs
import io.github.rosemoe.sora.text.CharPosition
import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import java.util.TreeMap
import org.appdevforall.codeonthego.plugins.extensions.DecorationSpan

/**
 * 无语法高亮文件（纯文本 / Markdown 等）的 spans：只叠加 [EditorDecorationProvider] 的前景色。
 *
 * <p><b>为什么需要</b>：00-stage 的 [EditorDecorationProvider] 原来只在 tree-sitter 的
 * `LineSpansGenerator` 里被调用，`.md` 这类没有 tree-sitter 语法的文件走 `EmptyLanguage`，
 * provider 永远不会执行。本类复用同样的注册表与合并语义，让插件装饰覆盖所有编辑器。
 *
 * <p>不做缓存：每次读取都按最新文档内容与当前 provider 计算（只读可见行，成本可忽略），
 * 插件启停/主题切换后重设语言或重绘即可立即反映，避免陈旧 spans。
 */
class DecoratedPlainTextSpans(private val content: Content) : Spans {

  override fun adjustOnInsert(start: CharPosition, end: CharPosition) {}

  override fun adjustOnDelete(start: CharPosition, end: CharPosition) {}

  override fun supportsModify(): Boolean = false

  override fun modify(): Spans.Modifier = throw UnsupportedOperationException()

  override fun getLineCount(): Int = content.lineCount

  override fun read(): Spans.Reader =
      object : Spans.Reader {
        private var spans: List<Span> = emptyList()

        override fun moveToLine(line: Int) {
          spans = lineSpans(line)
        }

        override fun getSpanCount(): Int = spans.size

        override fun getSpanAt(index: Int): Span = spans[index]

        override fun getSpansOnLine(line: Int): MutableList<Span> = ArrayList(lineSpans(line))
      }

  private fun lineSpans(line: Int): List<Span> {
    if (line < 0 || line >= content.lineCount) return emptyList()
    val base = mutableListOf(plainSpan(0))
    val providers = EditorDecorationRegistry.providers()
    if (providers.isEmpty()) return base
    val start = content.indexer.getCharPosition(line, 0).index
    val end = start + content.getColumnCount(line)
    if (end <= start) return base
    val decorations = ArrayList<DecorationSpan>()
    for (provider in providers) {
      val spans =
          try {
            provider.decorate(content, start, end, EditorDecorationRegistry.isDark)
          } catch (t: Throwable) {
            runCatching { android.util.Log.e(TAG, "Editor decoration provider failed", t) }
            continue
          }
      decorations.addAll(spans)
    }
    if (decorations.isEmpty()) return base
    return mergeDecorations(base, start, end, decorations)
  }

  /**
   * 把只改前景色的装饰区间合并进基础 spans（与 `LineSpansGenerator.mergeDecorations` 同一语义）：
   * 偏移是绝对字符下标，裁剪到当前行并换算成行内列号；装饰区间结束后恢复基础样式。
   */
  private fun mergeDecorations(
      list: MutableList<Span>,
      startIndex: Int,
      endIndex: Int,
      decorations: List<DecorationSpan>,
  ): MutableList<Span> {
    val lineLen = endIndex - startIndex
    val base = TreeMap<Int, Long>()
    for (span in list) base.putIfAbsent(span.column, span.style)
    val defaultStyle = TextStyle.makeStyle(EditorColorScheme.TEXT_NORMAL)

    fun baseStyleAt(col: Int): Long = base.floorEntry(col)?.value ?: defaultStyle

    val result = TreeMap<Int, Span>()
    for (span in list) result.putIfAbsent(span.column, span)

    for (decoration in decorations) {
      val start = (decoration.start - startIndex).coerceAtLeast(0)
      val end = (decoration.end - startIndex).coerceAtMost(lineLen)
      if (end <= start) continue

      var coveredStart = false
      for (col in result.subMap(start, true, end, false).keys.toList()) {
        result[col] = coloredSpan(col, result[col]!!.style, decoration.argb)
        if (col == start) coveredStart = true
      }
      if (!coveredStart) {
        result[start] = coloredSpan(start, baseStyleAt(start), decoration.argb)
      }
      if (end < lineLen && !result.containsKey(end)) {
        result[end] = SpanFactory.obtain(end, baseStyleAt(end))
      }
    }
    return ArrayList(result.values)
  }

  private fun coloredSpan(
      column: Int,
      style: Long,
      argb: Int,
  ): Span {
    val span = SpanFactory.obtain(column, style)
    span.setSpanExt(SpanExtAttrs.EXT_COLOR_RESOLVER, SpanConstColorResolver(argb, 0))
    return span
  }

  private fun plainSpan(column: Int): Span =
      SpanFactory.obtain(column, TextStyle.makeStyle(EditorColorScheme.TEXT_NORMAL))

  private companion object {
    const val TAG = "DecoratedPlainTextSpans"
  }
}
