/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidCodeStudio is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.utils

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.util.Locale

/**
 * Ubuntu 相关操作的审计日志（JSONL，追加写）。
 *
 * <p>文件位置：`filesDir/ubuntu/audit.jsonl`。每行一条 JSON：
 * `{"ts":"...","action":"...","detail":"...","success":true}`。
 * 写入时对字段做 JSON 转义，并把单行长度限制在 [MAX_LINE_LENGTH] 以内（超长 detail 截断）。
 */
object UbuntuAuditLog {

  const val MAX_LINE_LENGTH = 4096
  private const val MAX_ACTION_LENGTH = 200
  private val lock = Any()

  @JvmStatic
  fun auditFile(context: Context): File =
      File(context.applicationContext.filesDir, "ubuntu/audit.jsonl")

  /** JSON 字符串内容转义（不含两侧引号）。 */
  @JvmStatic
  fun escapeJson(value: String): String {
    val sb = StringBuilder(value.length + 8)
    for (ch in value) {
      when (ch) {
        '"' -> sb.append("\\\"")
        '\\' -> sb.append("\\\\")
        '\n' -> sb.append("\\n")
        '\r' -> sb.append("\\r")
        '\t' -> sb.append("\\t")
        '\b' -> sb.append("\\b")
        '\u000C' -> sb.append("\\f")
        else -> {
          if (ch < ' ') {
            sb.append(String.format(Locale.US, "\\u%04x", ch.code))
          } else {
            sb.append(ch)
          }
        }
      }
    }
    return sb.toString()
  }

  /**
   * 构造一行 JSON 记录（纯函数，便于单测）。超长内容会被截断，保证单行不超过
   * [MAX_LINE_LENGTH]。
   */
  @JvmStatic
  fun formatEntry(timestamp: String, action: String, detail: String, success: Boolean): String {
    fun build(a: String, d: String): String =
        "{\"ts\":\"" +
            escapeJson(timestamp) +
            "\",\"action\":\"" +
            escapeJson(a) +
            "\",\"detail\":\"" +
            escapeJson(d) +
            "\",\"success\":" +
            success +
            "}"

    val safeAction = if (action.length <= MAX_ACTION_LENGTH) action else action.take(MAX_ACTION_LENGTH)
    var d = detail
    var line = build(safeAction, d)
    if (line.length <= MAX_LINE_LENGTH) {
      return line
    }
    // 二分查找能放下的最长 detail 前缀（转义后按实际长度计）。
    var lo = 0
    var hi = d.length
    while (lo < hi) {
      val mid = (lo + hi + 1) / 2
      val candidate = build(safeAction, d.substring(0, mid) + "…")
      if (candidate.length <= MAX_LINE_LENGTH) lo = mid else hi = mid - 1
    }
    d = d.substring(0, lo) + "…"
    line = build(safeAction, d)
    return line
  }

  @JvmStatic
  @JvmOverloads
  fun record(context: Context, action: String, detail: String, success: Boolean = true) {
    val line = formatEntry(Instant.now().toString(), action, detail, success)
    val file = auditFile(context)
    synchronized(lock) {
      runCatching {
        file.parentFile?.mkdirs()
        FileOutputStream(file, true).use { out ->
          out.write((line + "\n").toByteArray(Charsets.UTF_8))
        }
      }
    }
  }

  /** 读取最后 [maxLines] 行；文件不存在或读取失败时返回空列表。 */
  @JvmStatic
  @JvmOverloads
  fun tail(context: Context, maxLines: Int = 100): List<String> {
    if (maxLines <= 0) return emptyList()
    val file = auditFile(context)
    return synchronized(lock) {
      runCatching {
        if (!file.isFile) return@runCatching emptyList()
        val lines = file.readLines(Charsets.UTF_8)
        if (lines.size <= maxLines) lines else lines.subList(lines.size - maxLines, lines.size)
      }.getOrDefault(emptyList())
    }
  }

  @JvmStatic
  fun clear(context: Context) {
    val file = auditFile(context)
    synchronized(lock) {
      runCatching {
        if (file.exists() && !file.delete()) {
          file.writeText("")
        }
      }
    }
  }
}
