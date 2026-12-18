package com.example.markdownpreview

import org.appdevforall.codeonthego.plugins.IPlugin
import org.appdevforall.codeonthego.plugins.PluginContext
import org.appdevforall.codeonthego.plugins.extensions.DecorationSpan
import org.appdevforall.codeonthego.plugins.extensions.EditorDecorationProvider

/**
 * 01 P2 示例：只通过 `EditorDecorationProvider` 给 Markdown 标题与强调标记着色。
 *
 * <p>宿主是特性无关的：它只调用 [decorate] 并把返回的前景色区间叠加到现有高亮上；
 * 具体着色规则完全由插件决定。这里演示：
 * - 返回的 span 使用绝对字符下标且落在 `[start, end)` 内；
 * - 深浅主题用不同颜色（`isDark`）；
 * - 不修改/抑制编辑器原有高亮。
 */
class MarkdownPreviewPlugin : IPlugin, EditorDecorationProvider {
  private var context: PluginContext? = null

  override fun initialize(context: PluginContext): Boolean {
    this.context = context
    return true
  }

  override fun activate(): Boolean {
    context?.logger?.info("Markdown preview decorations active")
    return true
  }

  override fun deactivate(): Boolean = true

  override fun dispose() {}

  override fun decorate(
      text: CharSequence,
      start: Int,
      end: Int,
      isDark: Boolean,
  ): List<DecorationSpan> {
    if (end <= start || start < 0 || end > text.length) return emptyList()
    val headingColor = if (isDark) 0xFF82AAFF.toInt() else 0xFF005CC5.toInt()
    val markerColor = if (isDark) 0xFFFFCB6B.toInt() else 0xFFB45309.toInt()
    val spans = mutableListOf<DecorationSpan>()

    // 只处理当前区间覆盖到的行（区间通常是一行）。
    var lineStart = start
    while (lineStart < end) {
      var lineEnd = lineStart
      while (lineEnd < end && text[lineEnd] != '\n') lineEnd++
      var cursor = lineStart
      while (cursor < lineEnd && (text[cursor] == ' ' || text[cursor] == '\t')) cursor++
      if (cursor < lineEnd && text[cursor] == '#') {
        var hashesEnd = cursor
        while (hashesEnd < lineEnd && text[hashesEnd] == '#') hashesEnd++
        spans += DecorationSpan(cursor, hashesEnd, markerColor)
        if (hashesEnd < lineEnd && text[hashesEnd] == ' ') hashesEnd++
        if (hashesEnd < lineEnd) {
          spans += DecorationSpan(hashesEnd, lineEnd, headingColor)
        }
      }
      lineStart = lineEnd + 1
    }
    return spans
  }
}
