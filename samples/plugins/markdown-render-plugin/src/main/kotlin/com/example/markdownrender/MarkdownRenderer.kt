package com.example.markdownrender

import java.util.Locale

/**
 * 无第三方依赖的轻量 Markdown → HTML 转换器，仅供离线预览使用。
 *
 * <p>所有原始文本先做 HTML 转义，链接/图片只允许 http(s)、mailto 与页内锚点，
 * 生成的页面不包含脚本。支持标题、围栏代码块、引用、有序/无序列表（可嵌套）、
 * 表格、分隔线、粗体/斜体/删除线/行内代码与链接。
 */
internal object MarkdownRenderer {

  fun render(markdown: String, title: String, dark: Boolean): String {
    val normalized = markdown.replace("\r\n", "\n").replace('\r', '\n')
    return page(renderBody(normalized), title, dark)
  }

  fun renderMessage(message: String, title: String, dark: Boolean): String =
      page("<p>${escapeHtml(message)}</p>", title, dark)

  private fun page(body: String, title: String, dark: Boolean): String = buildString {
    append("<!DOCTYPE html><html><head><meta charset=\"utf-8\">")
    append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">")
    append("<title>")
    append(escapeHtml(title))
    append("</title><style>")
    append(css(dark))
    append("</style></head><body><article class=\"markdown-body\">")
    append(body)
    append("</article></body></html>")
  }

  private fun renderBody(markdown: String): String {
    val lines = markdown.split('\n')
    val out = StringBuilder()
    var i = 0
    while (i < lines.size) {
      val line = lines[i]
      if (line.isBlank()) {
        i++
        continue
      }

      val fenceMatch = FENCE_OPEN.matchEntire(line)
      if (fenceMatch != null) {
        val fence = fenceMatch.groupValues[1]
        val info = fenceMatch.groupValues[2].trim()
        val fenceChar = if (fence[0] == '`') "`" else "~"
        val closeRegex = Regex("^\\s{0,3}$fenceChar{${fence.length},}\\s*$")
        val code = StringBuilder()
        i++
        while (i < lines.size && !closeRegex.matches(lines[i])) {
          if (code.isNotEmpty()) code.append('\n')
          code.append(lines[i])
          i++
        }
        if (i < lines.size) i++ // 跳过闭合围栏
        val language = info.substringBefore(' ').trim()
        val langClass =
            if (language.isNotEmpty() && language.all { it.isLetterOrDigit() || it in "_-+." }) {
              " class=\"language-${escapeHtml(language)}\""
            } else {
              ""
            }
        out.append("<pre><code").append(langClass).append(">")
        out.append(escapeHtml(code.toString()))
        out.append("</code></pre>")
        continue
      }

      val headingMatch = HEADING.matchEntire(line)
      if (headingMatch != null) {
        val level = headingMatch.groupValues[1].length
        out.append("<h").append(level).append(">")
        out.append(renderInline(headingMatch.groupValues[2]))
        out.append("</h").append(level).append(">")
        i++
        continue
      }

      if (i + 1 < lines.size && line.isNotBlank()) {
        val underline = lines[i + 1].trim()
        if (underline.matches(Regex("^=+$"))) {
          out.append("<h1>").append(renderInline(line.trim())).append("</h1>")
          i += 2
          continue
        }
        if (underline.matches(Regex("^-{2,}$"))) {
          out.append("<h2>").append(renderInline(line.trim())).append("</h2>")
          i += 2
          continue
        }
      }

      if (HORIZONTAL_RULE.matches(line)) {
        out.append("<hr>")
        i++
        continue
      }

      val quoteMatch = BLOCKQUOTE.matchEntire(line)
      if (quoteMatch != null) {
        val quoted = mutableListOf<String>()
        while (i < lines.size) {
          val match = BLOCKQUOTE.matchEntire(lines[i]) ?: break
          quoted += match.groupValues[1]
          i++
        }
        out.append("<blockquote>").append(renderBody(quoted.joinToString("\n"))).append("</blockquote>")
        continue
      }

      if (i + 1 < lines.size && isTableStart(line, lines[i + 1])) {
        val headers = splitTableRow(line)
        val alignments = splitTableRow(lines[i + 1]).map(::tableAlignment)
        out.append("<table><thead><tr>")
        for (column in headers.indices) {
          out.append("<th").append(alignments.getOrElse(column) { "" }).append(">")
          out.append(renderInline(headers[column]))
          out.append("</th>")
        }
        out.append("</tr></thead><tbody>")
        i += 2
        while (i < lines.size && lines[i].isNotBlank() && '|' in lines[i] && !isBlockFenceOrHeading(lines[i])) {
          val cells = splitTableRow(lines[i])
          out.append("<tr>")
          for (column in headers.indices) {
            out.append("<td").append(alignments.getOrElse(column) { "" }).append(">")
            out.append(renderInline(cells.getOrElse(column) { "" }))
            out.append("</td>")
          }
          out.append("</tr>")
          i++
        }
        out.append("</tbody></table>")
        continue
      }

      if (LIST_ITEM.containsMatchIn(line)) {
        val items = mutableListOf<ListItem>()
        while (i < lines.size) {
          val match = LIST_ITEM.matchEntire(lines[i])
          if (match != null) {
            val marker = match.groupValues[2]
            items +=
                ListItem(
                    indent = indentWidth(match.groupValues[1]),
                    ordered = marker.first().isDigit(),
                    text = match.groupValues[3].trim(),
                )
            i++
          } else if (lines[i].isNotBlank() && lines[i].first().isWhitespace() && items.isNotEmpty()) {
            val last = items[items.lastIndex]
            last.text = last.text + " " + lines[i].trim()
            i++
          } else {
            break
          }
        }
        appendList(out, items)
        continue
      }

      // 普通段落：收集到空行或下一个块级结构为止
      val paragraph = mutableListOf<String>()
      while (i < lines.size && lines[i].isNotBlank() && !isBlockStart(lines, i)) {
        paragraph += lines[i].trim()
        i++
      }
      if (paragraph.isNotEmpty()) {
        out.append("<p>").append(renderInline(paragraph.joinToString("\n"))).append("</p>")
      } else {
        // 理论上不可达；防御性推进避免死循环
        out.append("<p>").append(renderInline(lines[i].trim())).append("</p>")
        i++
      }
    }
    return out.toString()
  }

  private fun isBlockStart(lines: List<String>, index: Int): Boolean {
    val line = lines[index]
    if (FENCE_OPEN.matches(line) || HEADING.matches(line) || HORIZONTAL_RULE.matches(line)) {
      return true
    }
    if (BLOCKQUOTE.matches(line) || LIST_ITEM.containsMatchIn(line)) return true
    if (index + 1 < lines.size) {
      val next = lines[index + 1].trim()
      if (next.matches(Regex("^=+$")) || next.matches(Regex("^-{2,}$"))) return true
      if (isTableStart(line, lines[index + 1])) return true
    }
    return false
  }

  private fun isBlockFenceOrHeading(line: String): Boolean =
      FENCE_OPEN.matches(line) || HEADING.matches(line) || HORIZONTAL_RULE.matches(line)

  private fun appendList(out: StringBuilder, items: List<ListItem>) {
    val stack = ArrayDeque<ListLevel>()
    for (item in items) {
      while (stack.isNotEmpty() &&
          (item.indent < stack.last().indent ||
              (item.indent == stack.last().indent && item.ordered != stack.last().ordered))) {
        val level = stack.removeLast()
        out.append("</li></").append(level.tag).append(">")
      }
      if (stack.isEmpty()) {
        val tag = if (item.ordered) "ol" else "ul"
        stack.addLast(ListLevel(item.indent, item.ordered, tag))
        out.append('<').append(tag).append('>')
      } else if (item.indent > stack.last().indent) {
        val tag = if (item.ordered) "ol" else "ul"
        stack.addLast(ListLevel(item.indent, item.ordered, tag))
        out.append('<').append(tag).append('>')
      } else {
        out.append("</li>")
      }
      out.append("<li>").append(renderInline(item.text))
    }
    while (stack.isNotEmpty()) {
      val level = stack.removeLast()
      out.append("</li></").append(level.tag).append(">")
    }
  }

  private fun indentWidth(whitespace: String): Int {
    var width = 0
    for (c in whitespace) width += if (c == '\t') 4 else 1
    return width
  }

  private fun isTableStart(header: String, divider: String): Boolean {
    if ('|' !in header || '|' !in divider) return false
    val cells = splitTableRow(divider)
    return cells.isNotEmpty() && cells.all { TABLE_DIVIDER.matches(it) }
  }

  private fun splitTableRow(line: String): List<String> =
      line.trim().trim('|').split('|').map { it.trim() }

  private fun tableAlignment(cell: String): String = when {
    cell.startsWith(':') && cell.endsWith(':') -> " style=\"text-align:center\""
    cell.endsWith(':') -> " style=\"text-align:right\""
    cell.startsWith(':') -> " style=\"text-align:left\""
    else -> ""
  }

  private fun renderInline(raw: String): String {
    val tokens = mutableListOf<String>()
    fun token(html: String): String {
      tokens += html
      return "\u0000${tokens.size - 1}\u0000"
    }

    var text = raw.replace("\u0000", "")
    text = CODE_SPAN.replace(text) { match -> token("<code>${escapeHtml(match.groupValues[1])}</code>") }
    text =
        IMAGE.replace(text) { match ->
          val alt = match.groupValues[1]
          val url = safeUrl(match.groupValues[2])
          if (url != null) {
            token("<img src=\"$url\" alt=\"${escapeHtml(alt)}\">")
          } else {
            token(escapeHtml(alt))
          }
        }
    text =
        LINK.replace(text) { match ->
          val label = escapeHtml(match.groupValues[1])
          val url = safeUrl(match.groupValues[2])
          if (url != null) token("<a href=\"$url\">$label</a>") else token(label)
        }
    text = escapeHtml(text)
    text = STRONG_STAR.replace(text) { match -> "<strong>${match.groupValues[1]}</strong>" }
    text = STRONG_UNDERSCORE.replace(text) { match -> "<strong>${match.groupValues[1]}</strong>" }
    text = STRIKE.replace(text) { match -> "<del>${match.groupValues[1]}</del>" }
    text = EM_STAR.replace(text) { match -> "<em>${match.groupValues[1]}</em>" }
    text = EM_UNDERSCORE.replace(text) { match -> "<em>${match.groupValues[1]}</em>" }
    return TOKEN.replace(text) { match ->
      tokens.getOrElse(match.groupValues[1].toInt()) { match.value }
    }
  }

  private fun safeUrl(raw: String): String? {
    val url = raw.trim().removeSurrounding("<", ">")
    if (url.isEmpty()) return null
    val lower = url.lowercase(Locale.ROOT)
    val allowed =
        lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            lower.startsWith("mailto:") ||
            url.startsWith("#")
    return if (allowed) escapeHtml(url) else null
  }

  private fun escapeHtml(value: String): String = buildString(value.length + 16) {
    for (c in value) {
      when (c) {
        '&' -> append("&amp;")
        '<' -> append("&lt;")
        '>' -> append("&gt;")
        '"' -> append("&quot;")
        '\'' -> append("&#39;")
        else -> append(c)
      }
    }
  }

  private fun css(dark: Boolean): String {
    val bg = if (dark) "#1e1b19" else "#fffdf8"
    val fg = if (dark) "#eee6de" else "#2b2420"
    val heading = if (dark) "#fff7ef" else "#1f1915"
    val muted = if (dark) "#bcb0a5" else "#74675d"
    val accent = if (dark) "#ffc398" else "#b45309"
    val codeBg = if (dark) "#2c2724" else "#f5ede3"
    val border = if (dark) "#4a423c" else "#e6d9ca"
    val quoteBg = if (dark) "#2a2522" else "#fbf3e8"
    val quoteBorder = if (dark) "#a97b57" else "#d9a679"
    val thBg = if (dark) "#302a26" else "#f7f0e6"
    return """
      :root { color-scheme: ${if (dark) "dark" else "light"}; }
      * { box-sizing: border-box; }
      html, body { margin: 0; padding: 0; background: $bg; color: $fg; }
      body {
        font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "Noto Sans SC", "PingFang SC", sans-serif;
        font-size: 16px;
        line-height: 1.7;
        -webkit-text-size-adjust: 100%;
      }
      .markdown-body {
        max-width: 900px;
        margin: 0 auto;
        padding: 16px 20px 56px;
        word-wrap: break-word;
        overflow-wrap: break-word;
      }
      h1, h2, h3, h4, h5, h6 {
        color: $heading;
        line-height: 1.3;
        margin: 1.4em 0 0.6em;
        font-weight: 700;
      }
      h1 { font-size: 1.9em; margin-top: 0.2em; padding-bottom: 0.35em; border-bottom: 1px solid $border; }
      h2 { font-size: 1.5em; padding-bottom: 0.25em; border-bottom: 1px solid $border; }
      h3 { font-size: 1.25em; }
      h4 { font-size: 1.1em; }
      h5, h6 { font-size: 1em; color: $muted; }
      p { margin: 0.8em 0; }
      a { color: $accent; text-decoration: underline; text-underline-offset: 2px; }
      code {
        font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, "Liberation Mono", monospace;
        font-size: 0.9em;
        background: $codeBg;
        padding: 0.15em 0.35em;
        border-radius: 4px;
      }
      pre {
        background: $codeBg;
        padding: 12px 14px;
        border-radius: 10px;
        border: 1px solid $border;
        overflow-x: auto;
      }
      pre code { background: none; padding: 0; font-size: 0.88em; }
      blockquote {
        margin: 1em 0;
        padding: 0.2em 1em;
        border-left: 4px solid $quoteBorder;
        border-radius: 0 8px 8px 0;
        background: $quoteBg;
        color: $muted;
      }
      ul, ol { padding-left: 1.6em; margin: 0.7em 0; }
      li { margin: 0.3em 0; }
      li > ul, li > ol { margin: 0.2em 0; }
      hr { border: 0; border-top: 1px solid $border; margin: 1.6em 0; }
      table {
        border-collapse: collapse;
        width: 100%;
        margin: 1em 0;
        font-size: 0.95em;
        display: block;
        overflow-x: auto;
      }
      th, td { border: 1px solid $border; padding: 7px 11px; text-align: left; }
      th { background: $thBg; font-weight: 600; }
      img { max-width: 100%; height: auto; border-radius: 8px; }
      del { color: $muted; }
    """.trimIndent()
  }

  private data class ListItem(val indent: Int, val ordered: Boolean, var text: String)

  private data class ListLevel(val indent: Int, val ordered: Boolean, val tag: String)

  private val HEADING = Regex("^(#{1,6})\\s+(.*?)(?:\\s+#+)?\\s*$")
  private val FENCE_OPEN = Regex("^\\s{0,3}(`{3,}|~{3,})\\s*([^`]*)$")
  private val HORIZONTAL_RULE = Regex("^\\s{0,3}(?:(\\*\\s*){3,}|(-\\s*){3,}|(_\\s*){3,})$")
  private val BLOCKQUOTE = Regex("^\\s{0,3}>\\s?(.*)$")
  private val LIST_ITEM = Regex("^(\\s*)([-*+]|\\d+[.)])\\s+(.*)$")
  private val TABLE_DIVIDER = Regex("^:?-{3,}:?$")

  private val CODE_SPAN = Regex("`([^`\\n]+)`")
  private val IMAGE = Regex("!\\[([^\\]]*)\\]\\(\\s*([^)\\s]+)(?:\\s+\"[^\"]*\")?\\s*\\)")
  private val LINK = Regex("\\[([^\\]]+)\\]\\(\\s*([^)\\s]+)(?:\\s+\"[^\"]*\")?\\s*\\)")
  private val STRONG_STAR = Regex("\\*\\*([^*\\n]+)\\*\\*")
  private val STRONG_UNDERSCORE = Regex("__([^_\\n]+)__")
  private val STRIKE = Regex("~~([^~\\n]+)~~")
  private val EM_STAR = Regex("(?<!\\*)\\*([^*\\n]+)\\*(?!\\*)")
  private val EM_UNDERSCORE = Regex("(?<![\\w_])_([^_\\n]+)_(?![\\w_])")
  private val TOKEN = Regex("\u0000(\\d+)\u0000")
}
