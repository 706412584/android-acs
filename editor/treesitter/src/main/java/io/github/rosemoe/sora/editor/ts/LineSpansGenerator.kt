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

/**
 * ****************************************************************************
 * sora-editor - the awesome code editor for Android https://github.com/Rosemoe/sora-editor
 * Copyright (C) 2020-2023 Rosemoe
 *
 * This library is free software; you can redistribute it and/or modify it under the terms of the
 * GNU Lesser General Public License as published by the Free Software Foundation; either version
 * 2.1 of the License, or (at your option) any later version.
 *
 * This library is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without
 * even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License along with this library;
 * if not, write to the Free Software Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA
 * 02110-1301 USA
 *
 * Please contact Rosemoe by email 2073412493@qq.com if you need additional information or have any
 * questions
 * ****************************************************************************
 */
package io.github.rosemoe.sora.editor.ts

import com.tom.rv2ide.editor.decoration.EditorDecorationRegistry
import com.tom.rv2ide.treesitter.TSInputEdit
import com.tom.rv2ide.treesitter.TSQueryCapture
import com.tom.rv2ide.treesitter.TSQueryCursor
import com.tom.rv2ide.treesitter.TSTree
import com.tom.rv2ide.treesitter.api.TreeSitterQueryCapture
import com.tom.rv2ide.treesitter.api.safeExecQueryCursor
import io.github.rosemoe.sora.editor.ts.spans.TsSpanFactory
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
 * Spans generator for tree-sitter. Results are cached.
 *
 * Note that this implementation does not support external modifications.
 *
 * @author Rosemoe
 */
class LineSpansGenerator(
    internal var tree: TSTree,
    internal var lineCount: Int,
    private val content: Content,
    internal var theme: TsTheme,
    private val languageSpec: TsLanguageSpec,
    var scopedVariables: TsScopedVariables,
    private val spanFactory: TsSpanFactory,
) : Spans {

  companion object {

    const val CACHE_THRESHOLD = 60

    private const val TAG = "LineSpansGenerator"
  }

  private val caches = mutableListOf<SpanCache>()

  fun edit(edit: TSInputEdit) {
    tree.edit(edit)
  }

  fun queryCache(line: Int): MutableList<Span>? {
    for (i in 0 until caches.size) {
      val cache = caches[i]
      if (cache.line == line) {
        caches.removeAt(i)
        caches.add(0, cache)
        return cache.spans
      }
    }
    return null
  }

  fun pushCache(line: Int, spans: MutableList<Span>) {
    while (caches.size >= CACHE_THRESHOLD) {
      caches.removeAt(caches.size - 1)
    }
    caches.add(0, SpanCache(spans, line))
  }

  fun captureRegion(startIndex: Int, endIndex: Int): MutableList<Span> {
    val list = mutableListOf<Span>()

    if (!tree.canAccess()) {
      list.add(emptySpan(0))
      return list
    }

    val captures = mutableListOf<TSQueryCapture>()

    TSQueryCursor.create().use { cursor ->
      cursor.setByteRange(startIndex * 2, endIndex * 2)

      cursor.safeExecQueryCursor(
          query = languageSpec.tsQuery,
          tree = tree,
          recycleNodeAfterUse = true,
          debugLogging = false,
          debugName = "LineSpansGenerator.captureRegion()",
      ) { match ->
        if (languageSpec.queryPredicator.doPredicate(languageSpec.predicates, content, match)) {
          captures.addAll(match.captures)
        }
      }

      captures.sortBy { it.node.startByte }
      var lastIndex = 0

      for (capture in captures) {
        val startByte = capture.node.startByte
        val endByte = capture.node.endByte
        val start = (startByte / 2 - startIndex).coerceAtLeast(0)
        val pattern = capture.index
        // Do not add span for overlapping regions and out-of-bounds regions
        if (
            start >= lastIndex &&
                endByte / 2 >= startIndex &&
                startByte / 2 < endIndex &&
                (pattern !in languageSpec.localsScopeIndices &&
                    pattern !in languageSpec.localsDefinitionIndices &&
                    pattern !in languageSpec.localsDefinitionValueIndices &&
                    pattern !in languageSpec.localsMembersScopeIndices)
        ) {
          if (start != lastIndex) {
            list.addAll(createSpans(capture, lastIndex, start - 1, theme.normalTextStyle))
          }
          var style = 0L
          if (capture.index in languageSpec.localsReferenceIndices) {
            val def =
                scopedVariables.findDefinition(
                    startByte / 2,
                    endByte / 2,
                    content.substring(startByte / 2, endByte / 2),
                )
            if (def != null && def.matchedHighlightPattern != -1) {
              style = theme.resolveStyleForPattern(def.matchedHighlightPattern)
            }
            // This reference can not be resolved to its definition
            // but it can have its own fallback color by other captures
            // so continue to next capture
            if (style == 0L) {
              continue
            }
          }
          if (style == 0L) {
            style = theme.resolveStyleForPattern(capture.index)
          }
          if (style == 0L) {
            style = theme.normalTextStyle
          }
          val end = (endByte / 2 - startIndex).coerceAtMost(endIndex)
          list.addAll(createSpans(capture, start, end, style))
          lastIndex = end
        }

        (capture as? TreeSitterQueryCapture?)?.recycle()
      }

      if (lastIndex != endIndex) {
        list.add(emptySpan(lastIndex))
      }
    }
    if (list.isEmpty()) {
      list.add(emptySpan(0))
    }
    return applyDecorations(list, startIndex, endIndex)
  }

  // ---------------------------------------------------------------------------
  // 01 P2：插件编辑器装饰（EditorDecorationProvider）
  //
  // 基础 tree-sitter spans 生成后，把每个已注册 provider 对当前区间返回的前景色 span
  // 叠加进来；只改前景色、保留底层样式（粗体等），并维持渲染器要求的严格递增、不重叠顺序。
  // provider 在分析线程执行，拿到完整文档内容以便跨行计算上下文。
  // ---------------------------------------------------------------------------

  private fun applyDecorations(
      list: MutableList<Span>,
      startIndex: Int,
      endIndex: Int,
  ): MutableList<Span> {
    val providers = EditorDecorationRegistry.providers()
    if (providers.isEmpty() || endIndex <= startIndex) return list

    val isDark = EditorDecorationRegistry.isDark
    var decorations: ArrayList<DecorationSpan>? = null
    for (provider in providers) {
      val spans =
          try {
            provider.decorate(content, startIndex, endIndex, isDark)
          } catch (t: Throwable) {
            android.util.Log.e(TAG, "Editor decoration provider failed", t)
            continue
          }
      if (spans.isEmpty()) continue
      (decorations ?: ArrayList<DecorationSpan>().also { decorations = it }).addAll(spans)
    }

    val decos = decorations ?: return list
    return mergeDecorations(list, startIndex, endIndex, decos)
  }

  /**
   * 把叠加的只改前景色区间合并进 [list]。装饰偏移是绝对字符下标，裁剪到当前区间后换算为
   * 行内列号；基础样式快照用于在装饰区间结束后恢复原样式。
   */
  private fun mergeDecorations(
      list: MutableList<Span>,
      startIndex: Int,
      endIndex: Int,
      decorations: List<DecorationSpan>,
  ): MutableList<Span> {
    val lineLen = endIndex - startIndex
    val base = TreeMap<Int, Long>()
    for (s in list) base.putIfAbsent(s.column, s.style)
    val defaultStyle = TextStyle.makeStyle(EditorColorScheme.TEXT_NORMAL)

    fun baseStyleAt(col: Int): Long = base.floorEntry(col)?.value ?: defaultStyle

    val result = TreeMap<Int, Span>()
    for (s in list) result.putIfAbsent(s.column, s)

    for (d in decorations) {
      val s = (d.start - startIndex).coerceAtLeast(0)
      val e = (d.end - startIndex).coerceAtMost(lineLen)
      if (e <= s) continue

      var coveredStart = false
      for (col in result.subMap(s, true, e, false).keys.toList()) {
        result[col] = coloredSpan(col, result[col]!!.style, d.argb)
        if (col == s) coveredStart = true
      }
      if (!coveredStart) {
        result[s] = coloredSpan(s, baseStyleAt(s), d.argb)
      }
      if (e < lineLen && !result.containsKey(e)) {
        result[e] = SpanFactory.obtain(e, baseStyleAt(e))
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

  private fun createSpans(
      capture: TSQueryCapture,
      startColumn: Int,
      endColumn: Int,
      style: Long,
  ): List<Span> {
    val spans = spanFactory.createSpans(capture, startColumn, style)
    if (spans.size > 1) {
      var prevCol = spans[0].column
      if (prevCol > endColumn) {
        throw IndexOutOfBoundsException(
            "Span's column is out of bounds! column=$prevCol, endColumn=$endColumn"
        )
      }
      for (i in 1..spans.lastIndex) {
        val col = spans[i].column
        if (col <= prevCol) {
          throw IllegalStateException("Spans must not overlap! prevCol=$prevCol, col=$col")
        }
        if (col > endColumn) {
          throw IndexOutOfBoundsException(
              "Span's column is out of bounds! column=$col, endColumn=$endColumn"
          )
        }
        prevCol = col
      }
    }
    return spans
  }

  private fun emptySpan(column: Int): Span {
    return SpanFactory.obtain(column, TextStyle.makeStyle(EditorColorScheme.TEXT_NORMAL))
  }

  override fun adjustOnInsert(start: CharPosition, end: CharPosition) {}

  override fun adjustOnDelete(start: CharPosition, end: CharPosition) {}

  override fun read() =
      object : Spans.Reader {

        private var spans = mutableListOf<Span>()

        override fun moveToLine(line: Int) {
          try {
            if (line < 0 || line >= lineCount) {
              spans = mutableListOf()
              return
            }
            val cached = queryCache(line)
            if (cached != null) {
              spans = cached
              return
            }
            val start = content.indexer.getCharPosition(line, 0).index
            val end = start + content.getColumnCount(line)
            spans = captureRegion(start, end)
            pushCache(line, spans)
          } catch (err: Throwable) {
            err.printStackTrace()
          }
        }

        override fun getSpanCount() = spans.size

        override fun getSpanAt(index: Int) = spans[index]

        override fun getSpansOnLine(line: Int): MutableList<Span> {
          try {
            val cached = queryCache(line)
            if (cached != null) {
              return ArrayList(cached)
            }
            val start = content.indexer.getCharPosition(line, 0).index
            val end = start + content.getColumnCount(line)
            return captureRegion(start, end)
          } catch (err: Throwable) {
            err.printStackTrace()
            throw err
          }
        }
      }

  override fun supportsModify() = false

  override fun modify(): Spans.Modifier {
    throw UnsupportedOperationException()
  }

  override fun getLineCount() = lineCount
}

data class SpanCache(val spans: MutableList<Span>, val line: Int)
