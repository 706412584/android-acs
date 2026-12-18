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

package com.tom.rv2ide.templates.cgt.catalog

import org.json.JSONArray
import org.json.JSONObject

/**
 * 远程模板目录中的一项（06 阶段 3）。
 *
 * @property id 稳定标识（目录内唯一）
 * @property version 版本号（数字段比较，见 [TemplateVersion]）
 * @property fileName 发布资产名（`.cgt`，两侧三源同名）
 * @property sha256 归档 SHA-256（小写十六进制，64 位）
 * @property size 归档字节数
 * @property minFormat 归档要求的最低目录/归档格式版本
 * @property minAcsVersionCode 归档要求的最低 ACS versionCode（0 = 不限制）
 * @property experimental 实验性模板（实验开关关闭时隐藏或标不可安装）
 */
data class TemplateCatalogEntry(
    val id: String,
    val name: String,
    val description: String,
    val version: String,
    val fileName: String,
    val sha256: String,
    val size: Long,
    val minFormat: Int = TemplateCatalog.CURRENT_FORMAT,
    val minAcsVersionCode: Int = 0,
    val experimental: Boolean = false,
    val category: String = "android",
)

/**
 * 远程模板目录（`catalog.json`）。
 *
 * @property schema 目录 schema 版本（当前只认 1）
 * @property updatedAt 目录更新时间（ISO-8601，仅展示/日志）
 * @property signature 对「去掉 `signature` 字段的规范化 JSON」的 ECDSA P-256 签名（Base64）
 * @property keyId 签名公钥标识（对应 [TemplateCatalogKeys.PUBLIC_KEYS]）
 * @property fromCache 结果来自离线缓存（非 JSON 字段，运行时标记）
 */
data class TemplateCatalog(
    val schema: Int = SCHEMA_VERSION,
    val updatedAt: String,
    val templates: List<TemplateCatalogEntry>,
    val signature: String? = null,
    val keyId: String? = null,
    val fromCache: Boolean = false,
) {
  companion object {
    const val SCHEMA_VERSION = 1

    /** 当前客户端理解的归档格式版本。 */
    const val CURRENT_FORMAT = 1

    private val SHA256_HEX = Regex("^[0-9a-fA-F]{64}$")
    private val SAFE_FILE_NAME = Regex("^[A-Za-z0-9][A-Za-z0-9._-]*$")

    /**
     * 解析并校验目录 JSON。
     *
     * @throws IllegalArgumentException 字段缺失、非法或 schema 不受支持
     */
    @JvmStatic
    fun parse(json: String): TemplateCatalog {
      val root =
          try {
            JSONObject(json)
          } catch (e: Exception) {
            throw IllegalArgumentException("Template catalog is not valid JSON", e)
          }
      val schema = root.optInt("schema", SCHEMA_VERSION)
      require(schema in 1..SCHEMA_VERSION) { "Unsupported template catalog schema $schema" }
      val updatedAt = root.requireString("updatedAt")
      val array =
          root.optJSONArray("templates")
              ?: throw IllegalArgumentException("Template catalog is missing 'templates'")
      val entries = ArrayList<TemplateCatalogEntry>(array.length())
      val seenIds = HashSet<String>()
      for (i in 0 until array.length()) {
        val obj =
            array.optJSONObject(i)
                ?: throw IllegalArgumentException("Template catalog entry #$i is not an object")
        val entry = parseEntry(obj, i)
        require(seenIds.add(entry.id)) { "Duplicate template catalog id '${entry.id}'" }
        entries += entry
      }
      return TemplateCatalog(
          schema = schema,
          updatedAt = updatedAt,
          templates = entries,
          signature = root.stringOrNull("signature"),
          keyId = root.stringOrNull("keyId"),
      )
    }

    private fun parseEntry(
        obj: JSONObject,
        index: Int,
    ): TemplateCatalogEntry {
      fun required(key: String): String =
          obj.stringOrNull(key)?.takeIf { it.isNotBlank() }
              ?: throw IllegalArgumentException("Template catalog entry #$index is missing '$key'")

      val sha256 = required("sha256")
      require(SHA256_HEX.matches(sha256)) {
        "Template catalog entry #$index has an invalid sha256 '$sha256'"
      }
      val fileName = required("fileName")
      require(isSafeFileName(fileName)) {
        "Template catalog entry #$index has an unsafe fileName '$fileName'"
      }
      require(fileName.endsWith(".cgt", ignoreCase = true)) {
        "Template catalog entry #$index fileName must end with .cgt: '$fileName'"
      }
      require(obj.has("size")) { "Template catalog entry #$index is missing 'size'" }
      val size = obj.optLong("size", -1)
      require(size >= 0) { "Template catalog entry #$index has an invalid size $size" }
      return TemplateCatalogEntry(
          id = required("id"),
          name = required("name"),
          description = obj.stringOrNull("description").orEmpty(),
          version = required("version"),
          fileName = fileName,
          sha256 = sha256.lowercase(),
          size = size,
          minFormat = obj.optInt("minFormat", CURRENT_FORMAT),
          minAcsVersionCode = obj.optInt("minAcsVersionCode", 0),
          experimental = obj.optBoolean("experimental", false),
          category = obj.stringOrNull("category")?.takeIf { it.isNotBlank() } ?: "android",
      )
    }

    /** 只允许纯文件名：不含路径分隔符、`..` 或控制字符。 */
    @JvmStatic
    fun isSafeFileName(name: String): Boolean =
        name.isNotEmpty() &&
            name != "." &&
            name != ".." &&
            name.none { it.isISOControl() } &&
            !name.contains('/') &&
            !name.contains('\\') &&
            SAFE_FILE_NAME.matches(name)

    /**
     * 待签名字节：去掉 `signature` 字段后的规范化 JSON（键按字典序、无空白、UTF-8）。
     *
     * 与发布脚本的 `json.dumps(..., sort_keys=True, separators=(",", ":"), ensure_ascii=False)`
     * 逐字一致。
     */
    @JvmStatic
    fun canonicalBytesForSignature(json: String): ByteArray {
      val root = JSONObject(json)
      root.remove("signature")
      return canonicalize(root).toByteArray(Charsets.UTF_8)
    }

    /** 递归按键排序的紧凑 JSON。 */
    @JvmStatic
    fun canonicalize(value: Any?): String =
        when (value) {
          null, JSONObject.NULL -> "null"
          is JSONObject -> {
            // Android's JSONObject exposes keys() (keySet() is not on the framework API).
            val keys = ArrayList<String>()
            val iterator = value.keys()
            while (iterator.hasNext()) keys += iterator.next()
            keys
                .sorted()
                .joinToString(",", "{", "}") { key ->
                  JSONObject.quote(key) + ":" + canonicalize(value.opt(key))
                }
          }
          is JSONArray ->
              (0 until value.length()).joinToString(",", "[", "]") { canonicalize(value.opt(it)) }
          is String -> JSONObject.quote(value)
          is Boolean, is Number -> value.toString()
          else -> JSONObject.quote(value.toString())
        }

    private fun JSONObject.stringOrNull(key: String): String? =
        if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

    private fun JSONObject.requireString(key: String): String =
        stringOrNull(key)?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Template catalog is missing '$key'")
  }
}
