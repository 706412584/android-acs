/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.artificial.agent.manage

/** 批量粘贴解析出的一条 key。 */
data class BulkKeyEntry(
    val label: String,
    val value: String,
    val enabled: Boolean = true,
)

/** 批量粘贴结果：成功条目与不能识别的行号（1-based）。 */
data class BulkKeyParseResult(
    val entries: List<BulkKeyEntry>,
    val skippedLines: List<Int>,
)

/**
 * 批量粘贴解析。
 *
 * <p>格式（每行一条）：
 * <ul>
 *   <li>{@code 备注<TAB>key}；</li>
 *   <li>{@code 备注|key}（没有 TAB 时按第一个 | 切分）；</li>
 *   <li>或整行就是 key。</li>
 * </ul>
 * 空行与 {@code #} 开头的注释行直接跳过；value 含空白字符视为无效；
 * 按 value 去重（保留首次出现）。
 *
 * <p>纯 Kotlin 无 Android 依赖，JVM 单测直接覆盖。
 */
object ProviderKeyBulkParser {

  fun parse(raw: String): BulkKeyParseResult {
    val entries = mutableListOf<BulkKeyEntry>()
    val skipped = mutableListOf<Int>()
    if (raw.isBlank()) {
      return BulkKeyParseResult(entries, skipped)
    }
    if (raw.trim().startsWith("[")) {
      return parseJsonArray(raw.trim())
    }
    val seen = HashSet<String>()
    raw.split(Regex("\\r?\\n")).forEachIndexed { index, original ->
      val line = original.trim()
      if (line.isEmpty() || line.startsWith("#")) {
        skipped.add(index + 1)
        return@forEachIndexed
      }
      val tab = line.indexOf('\t')
      val pipe = line.indexOf('|')
      val separator = if (tab >= 0) tab else pipe
      val label: String
      val value: String
      if (separator >= 0) {
        label = line.substring(0, separator).trim()
        value = line.substring(separator + 1).trim()
      } else {
        label = ""
        value = line
      }
      if (value.isEmpty() || value.any { it.isWhitespace() }) {
        skipped.add(index + 1)
        return@forEachIndexed
      }
      if (!seen.add(value)) {
        skipped.add(index + 1)
        return@forEachIndexed
      }
      entries.add(BulkKeyEntry(label = label, value = value))
    }
    return BulkKeyParseResult(entries, skipped)
  }

  /** 解析导出的 JSON 数组（同时支持导入旧格式）。 */
  private fun parseJsonArray(raw: String): BulkKeyParseResult {
    val entries = mutableListOf<BulkKeyEntry>()
    val skipped = mutableListOf<Int>()
    try {
      val array = org.json.JSONArray(raw)
      val seen = HashSet<String>()
      for (index in 0 until array.length()) {
        val objectValue = array.optJSONObject(index)
        val value = objectValue?.optString("value", "").orEmpty().trim()
        if (value.isEmpty() || !seen.add(value)) {
          skipped.add(index + 1)
          continue
        }
        entries.add(
            BulkKeyEntry(
                label = objectValue?.optString("label", "").orEmpty(),
                value = value,
                enabled = objectValue?.optBoolean("enabled", true) ?: true,
            ))
      }
    } catch (e: Exception) {
      // 坏 JSON 整块视为不可识别，交给调用方提示。
      return BulkKeyParseResult(emptyList(), listOf(1))
    }
    return BulkKeyParseResult(entries, skipped)
  }

  /**
   * 解析用户输入的轮换状态码（逗号/空格分隔）。
   *
   * @return 去重后的状态码；任一值不是 100..599 的整数时返回 null
   */
  fun parseStatusCodes(raw: String): List<Int>? {
    val text = raw.trim()
    if (text.isEmpty()) {
      return emptyList()
    }
    val codes = mutableListOf<Int>()
    for (part in text.split(Regex("[,\\s，]+"))) {
      val token = part.trim()
      if (token.isEmpty()) {
        continue
      }
      val code = token.toIntOrNull() ?: return null
      if (code < 100 || code > 599) {
        return null
      }
      if (!codes.contains(code)) {
        codes.add(code)
      }
    }
    return codes
  }
}
