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

package com.tom.rv2ide.ubuntu

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** 一个可在 Ubuntu 容器里常驻运行的服务定义。 */
data class UbuntuServiceSpec @JvmOverloads constructor(
    val id: String,
    val title: String,
    val command: String,
    val port: Int? = null,
    val autoRestart: Boolean = false,
)

/**
 * 内置服务模板 + 用户自定义服务（`filesDir/ubuntu/services.json`）。
 *
 * <p>内置 id 不允许被自定义文件覆盖，避免用户改坏一键配置；自定义服务按文件顺序追加。
 */
object UbuntuServiceProfiles {

  private val ID_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]*$")
  private val lock = Any()

  @JvmStatic
  fun builtIns(): List<UbuntuServiceSpec> =
      listOf(
          UbuntuServiceSpec(
              id = "redis",
              title = "Redis (6379)",
              command = "redis-server --daemonize no",
              port = 6379,
              autoRestart = false,
          ),
          UbuntuServiceSpec(
              id = "nginx",
              title = "Nginx（默认 80，预览请配置 8080）",
              command = "nginx -g 'daemon off;'",
              port = 8080,
              autoRestart = false,
          ),
          UbuntuServiceSpec(
              id = "python-http",
              title = "Python HTTP 服务器 (8000)",
              command = "python3 -m http.server 8000",
              port = 8000,
              autoRestart = false,
          ),
      )

  @JvmStatic
  fun isValidId(id: String): Boolean = ID_PATTERN.matches(id)

  private fun isValidSpec(spec: UbuntuServiceSpec): Boolean {
    if (!isValidId(spec.id)) return false
    if (spec.command.isBlank()) return false
    val port = spec.port
    return port == null || port in 1..65535
  }

  /** 内置优先：同名 id 的自定义项被忽略，其余自定义项按原顺序追加。 */
  @JvmStatic
  fun merge(
      builtIns: List<UbuntuServiceSpec>,
      custom: List<UbuntuServiceSpec>,
  ): List<UbuntuServiceSpec> {
    val out = LinkedHashMap<String, UbuntuServiceSpec>()
    for (spec in builtIns) {
      out[spec.id] = spec
    }
    for (spec in custom) {
      if (!out.containsKey(spec.id)) {
        out[spec.id] = spec
      }
    }
    return out.values.toList()
  }

  /**
   * 解析 services.json。支持三种形态：JSON 数组、`{"services":[...]}`、
   * 或 `{ "<id>": { "command": ... } }` 映射。损坏/无效条目跳过，不抛异常。
   */
  @JvmStatic
  fun parseJson(text: String?): List<UbuntuServiceSpec> {
    if (text.isNullOrBlank()) return emptyList()
    val trimmed = text.trim()
    val array: JSONArray =
        try {
          if (trimmed.startsWith("[")) {
            JSONArray(trimmed)
          } else {
            val root = JSONObject(trimmed)
            val explicit = root.optJSONArray("services")
            if (explicit != null) {
              explicit
            } else {
              val built = JSONArray()
              val keys = root.keys()
              while (keys.hasNext()) {
                val key = keys.next()
                val value = root.optJSONObject(key)
                if (value != null) {
                  val spec = parseSpec(value, fallbackId = key)
                  if (spec != null) {
                    built.put(specToJson(spec))
                  }
                }
              }
              built
            }
          }
        } catch (_: JSONException) {
          return emptyList()
        }
    val out = ArrayList<UbuntuServiceSpec>()
    val seen = HashSet<String>()
    for (i in 0 until array.length()) {
      val item = array.optJSONObject(i) ?: continue
      val spec = parseSpec(item) ?: continue
      if (seen.add(spec.id)) {
        out.add(spec)
      }
    }
    return out
  }

  private fun parseSpec(obj: JSONObject, fallbackId: String = ""): UbuntuServiceSpec? {
    val id = obj.optString("id", "").trim().ifEmpty { fallbackId }.trim()
    if (id.isEmpty() || !isValidId(id)) return null
    val command = obj.optString("command", "").trim()
    if (command.isEmpty()) return null
    val title = obj.optString("title", "").trim().ifEmpty { id }
    val hasPort = obj.has("port") && !obj.isNull("port")
    val port: Int? =
        if (hasPort) {
          val raw = obj.opt("port")
          val value =
              when (raw) {
                is Number -> raw.toInt()
                is String -> raw.trim().toIntOrNull()
                else -> null
              }
          if (value == null || value !in 1..65535) return null
          value
        } else {
          null
        }
    val autoRestart =
        if (obj.has("autoRestart")) obj.optBoolean("autoRestart", false)
        else obj.optBoolean("auto_restart", false)
    return UbuntuServiceSpec(id, title, command, port, autoRestart)
  }

  private fun specToJson(spec: UbuntuServiceSpec): JSONObject =
      JSONObject().apply {
        put("id", spec.id)
        put("title", spec.title)
        put("command", spec.command)
        if (spec.port != null) {
          put("port", spec.port)
        }
        put("autoRestart", spec.autoRestart)
      }

  @JvmStatic
  fun toJson(specs: List<UbuntuServiceSpec>): String {
    val array = JSONArray()
    for (spec in specs) {
      array.put(specToJson(spec))
    }
    return JSONObject().put("services", array).toString(2)
  }

  @JvmStatic
  fun loadCustom(file: File): List<UbuntuServiceSpec> {
    if (!file.isFile) return emptyList()
    return try {
      parseJson(file.readText(Charsets.UTF_8))
    } catch (_: Exception) {
      emptyList()
    }
  }

  @JvmStatic
  fun saveCustom(file: File, spec: UbuntuServiceSpec): Boolean {
    if (!isValidSpec(spec)) return false
    if (builtIns().any { it.id == spec.id }) return false
    synchronized(lock) {
      val map = LinkedHashMap<String, UbuntuServiceSpec>()
      for (existing in loadCustom(file)) {
        map[existing.id] = existing
      }
      map[spec.id] = spec
      return writeCustom(file, map.values.toList())
    }
  }

  @JvmStatic
  fun removeCustom(file: File, id: String): Boolean {
    if (builtIns().any { it.id == id }) return false
    synchronized(lock) {
      val existing = loadCustom(file)
      val remaining = existing.filter { it.id != id }
      if (remaining.size == existing.size) return false
      return writeCustom(file, remaining)
    }
  }

  private fun writeCustom(file: File, specs: List<UbuntuServiceSpec>): Boolean {
    return try {
      file.parentFile?.mkdirs()
      file.writeText(toJson(specs), Charsets.UTF_8)
      true
    } catch (_: Exception) {
      false
    }
  }

  @JvmStatic
  fun listSpecs(context: Context): List<UbuntuServiceSpec> =
      merge(builtIns(), loadCustom(UbuntuPaths.customServicesFile(context)))

  @JvmStatic
  fun findSpec(context: Context, id: String): UbuntuServiceSpec? =
      listSpecs(context).firstOrNull { it.id == id }

  @JvmStatic
  fun saveCustom(context: Context, spec: UbuntuServiceSpec): Boolean =
      saveCustom(UbuntuPaths.customServicesFile(context), spec)

  @JvmStatic
  fun removeCustom(context: Context, id: String): Boolean =
      removeCustom(UbuntuPaths.customServicesFile(context), id)
}
