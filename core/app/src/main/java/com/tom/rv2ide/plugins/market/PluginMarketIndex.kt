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
package com.tom.rv2ide.plugins.market

import org.json.JSONObject

/**
 * 市场清单（仓库根目录的 `index.json`）。
 *
 * <p>容错策略与模板目录一致：整份 JSON 坏掉视为不可用（调用方回退缓存）；单条不合格只丢
 * 那一条；未知键忽略，方便以后加签名/统计字段。
 */
data class PluginMarketIndex(
  val schemaVersion: Int = 1,
  val plugins: List<MarketPlugin> = emptyList(),
) {
  companion object {
    const val SUPPORTED_SCHEMA = 1

    private val SHA256 = Regex("^[0-9a-f]{64}$")
    private val PLUGIN_ID = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")

    fun parse(text: String): PluginMarketIndex {
      val root = JSONObject(text)
      val schema = root.optInt("schemaVersion", 1)
      val array = root.optJSONArray("plugins") ?: return PluginMarketIndex(schema, emptyList())
      val plugins = buildList {
        for (index in 0 until array.length()) {
          array.optJSONObject(index)?.let { entry -> parseEntry(entry)?.let { add(it) } }
        }
      }
      return PluginMarketIndex(schema, plugins)
    }

    private fun parseEntry(json: JSONObject): MarketPlugin? {
      val id = json.optString("id").trim()
      if (!PLUGIN_ID.matches(id)) return null
      val version = json.optString("version").trim()
      if (version.isEmpty()) return null
      val url = json.optString("downloadUrl").trim()
      if (!url.startsWith("https://")) return null
      val sha = json.optString("sha256").trim().lowercase()
      if (!SHA256.matches(sha)) return null
      val size = json.optLong("sizeBytes", 0L)
      if (size < 0) return null
      return MarketPlugin(
        id = id,
        name = json.optString("name").trim().ifBlank { id },
        description = json.optString("description"),
        nameZh = json.optString("nameZh").trim(),
        descriptionZh = json.optString("descriptionZh").trim(),
        version = version,
        publisher = json.optString("publisher"),
        category = json.optString("category"),
        homepage = json.optString("homepage"),
        architectures = json.stringList("architectures"),
        permissions = json.stringList("permissions"),
        downloadUrl = url,
        sha256 = sha,
        sizeBytes = size,
        minAppVersionCode = json.optLong("minAppVersionCode", 0L),
        trust = TrustLevel.parse(json.optString("trust")),
        updatedAt = json.optString("updatedAt"),
      )
    }

    private fun JSONObject.stringList(key: String): List<String> {
      val array = optJSONArray(key) ?: return emptyList()
      return buildList {
        for (index in 0 until array.length()) {
          array.optString(index).takeIf { it.isNotBlank() }?.let { add(it) }
        }
      }
    }
  }
}

/** 简单的语义化版本比较：按数字段逐段比较，缺失段按 0。 */
fun isNewerVersion(candidate: String, current: String): Boolean {
  fun parts(value: String) = value.split('.', '-', '+').map { segment ->
    segment.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
  }

  val a = parts(candidate)
  val b = parts(current)
  val size = maxOf(a.size, b.size)
  for (index in 0 until size) {
    val left = a.getOrElse(index) { 0 }
    val right = b.getOrElse(index) { 0 }
    if (left != right) return left > right
  }
  return false
}