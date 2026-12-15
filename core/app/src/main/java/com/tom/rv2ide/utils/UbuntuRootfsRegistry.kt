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
import com.tom.rv2ide.proot.LinuxContainer
import com.tom.rv2ide.proot.ProotLayout
import com.tom.rv2ide.proot.UbuntuBase
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** 一个已注册的 rootfs（目录、发行版信息与来源）。 */
data class RootfsEntry @JvmOverloads constructor(
    val id: String,
    val name: String,
    val distro: String,
    val version: String,
    val path: String,
    val source: String,
    val createdAt: Long,
    val marker: String = ProotLayout.MARKER,
)

/**
 * 多 rootfs/发行版注册表与当前激活 rootfs。
 *
 * <p>注册表存放在 `filesDir/linux/rootfs-registry.json`，写入采用「临时文件 + 原子改名」，
 * 避免进程被杀时留下半截 JSON。老版本只有单个 `linux/ubuntu-26.04` 目录：注册表不存在时
 * 会自动为它补一条默认记录（id `ubuntu-26.04`，distro `ubuntu`，version `26.04.1`）。
 */
object UbuntuRootfsRegistry {

  const val REGISTRY_FILE_NAME = "rootfs-registry.json"
  const val DEFAULT_ID = "ubuntu-${UbuntuBase.SERIES}"
  const val DEFAULT_ROOTFS_NAME = "ubuntu-${UbuntuBase.SERIES}"

  private const val JSON_VERSION = 1
  private val SAFE_NAME = Regex("^[A-Za-z0-9._-]+$")
  private val RESERVED_NAMES = setOf("snapshots", "cache", "libcompat", "logs", "workspace")

  /** rootfs 目录名只允许 `[A-Za-z0-9._-]+`，并拒绝 `.`、`..` 与路径分隔符。 */
  @JvmStatic
  fun isValidRootfsName(name: String): Boolean {
    if (name.isEmpty() || name == "." || name == "..") return false
    if (name.contains("..")) return false
    if (!SAFE_NAME.matches(name)) return false
    if (name in RESERVED_NAMES) return false
    if (name == ProotLayout.STAGING_NAME) return false
    if (name.endsWith("-staging")) return false
    if (name.startsWith(".oci-") || name.startsWith(".restore-") || name.startsWith(".clone-")) {
      return false
    }
    return true
  }

  @JvmStatic
  fun linuxDir(context: Context): File = File(context.applicationContext.filesDir, "linux")

  private fun registryFile(linuxDir: File): File = File(linuxDir, REGISTRY_FILE_NAME)

  private data class RegistryState(val activeId: String, val entries: List<RootfsEntry>)

  private fun readJson(linuxDir: File, key: String): String {
    val file = registryFile(linuxDir)
    if (!file.isFile) return ""
    return runCatching { JSONObject(file.readText(Charsets.UTF_8)).optString(key, "") }
        .getOrDefault("")
  }

  private fun loadEntries(linuxDir: File): List<RootfsEntry> {
    val file = registryFile(linuxDir)
    if (!file.isFile) return emptyList()
    return runCatching {
      val root = JSONObject(file.readText(Charsets.UTF_8))
      val arr = root.optJSONArray("entries") ?: JSONArray()
      val list = ArrayList<RootfsEntry>(arr.length())
      for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val id = o.optString("id", "").takeIf { it.isNotBlank() } ?: continue
        val path = o.optString("path", "")
        val name = o.optString("name", "").ifBlank { id }
        list +=
            RootfsEntry(
                id = id,
                name = name,
                distro = o.optString("distro", "").ifBlank { "unknown" },
                version = o.optString("version", ""),
                path = path,
                source = o.optString("source", ""),
                createdAt = o.optLong("createdAt", 0L),
                marker = o.optString("marker", ProotLayout.MARKER).ifBlank { ProotLayout.MARKER },
            )
      }
      list
    }.getOrDefault(emptyList())
  }

  private fun persist(linuxDir: File, activeId: String, entries: List<RootfsEntry>) {
    linuxDir.mkdirs()
    val root = JSONObject()
    root.put("version", JSON_VERSION)
    root.put("activeId", activeId)
    val arr = JSONArray()
    for (e in entries) {
      val o = JSONObject()
      o.put("id", e.id)
      o.put("name", e.name)
      o.put("distro", e.distro)
      o.put("version", e.version)
      o.put("path", e.path)
      o.put("source", e.source)
      o.put("createdAt", e.createdAt)
      o.put("marker", e.marker)
      arr.put(o)
    }
    root.put("entries", arr)
    val tmp = File(linuxDir, "$REGISTRY_FILE_NAME.tmp")
    tmp.writeText(root.toString(2), Charsets.UTF_8)
    val source = tmp.toPath()
    val target = registryFile(linuxDir).toPath()
    try {
      Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (_: Exception) {
      try {
        Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
      } catch (_: Exception) {
        runCatching { tmp.copyTo(registryFile(linuxDir), overwrite = true) }
        tmp.delete()
      }
    }
  }

  /** 默认（老版本）rootfs 的注册条目。version 固定为 `UbuntuBase.VERSION`（26.04.1）。 */
  @JvmStatic
  fun defaultEntry(linuxDir: File): RootfsEntry {
    val dir = File(linuxDir, DEFAULT_ROOTFS_NAME)
    val modified = dir.lastModified()
    return RootfsEntry(
        id = DEFAULT_ID,
        name = "Ubuntu ${UbuntuBase.SERIES}",
        distro = "ubuntu",
        version = UbuntuBase.VERSION,
        path = dir.absolutePath,
        source = "builtin",
        createdAt = if (modified > 0L) modified else 0L,
        marker = ProotLayout.MARKER,
    )
  }

  private fun loadState(linuxDir: File): RegistryState {
    val entries = loadEntries(linuxDir).toMutableList()
    val defaultDir = File(linuxDir, DEFAULT_ROOTFS_NAME)
    if (defaultDir.isDirectory &&
        entries.none { it.id == DEFAULT_ID || sameDir(linuxDir, it, defaultDir) }) {
      entries.add(0, defaultEntry(linuxDir))
    }
    var active = readJson(linuxDir, "activeId")
    if (active.isBlank() || entries.none { it.id == active }) {
      active =
          when {
            entries.any { it.id == DEFAULT_ID } -> DEFAULT_ID
            entries.isNotEmpty() -> entries.first().id
            else -> DEFAULT_ID
          }
    }
    return RegistryState(active, entries)
  }

  private fun sameDir(linuxDir: File, entry: RootfsEntry, dir: File): Boolean {
    val entryPath = entry.path.ifBlank { File(linuxDir, entry.id).absolutePath }
    return runCatching { File(entryPath).canonicalFile == dir.canonicalFile }.getOrDefault(false)
  }

  /** 当前激活 rootfs 所在目录名（LinuxContainer 的 `rootfsName`）。 */
  @JvmStatic
  fun entryDirName(entry: RootfsEntry?, linuxDir: File): String {
    if (entry == null) return DEFAULT_ROOTFS_NAME
    val pathName = entry.path.takeIf { it.isNotBlank() }?.let { File(it).name }.orEmpty()
    val candidate = pathName.ifBlank { entry.id }
    return if (isValidRootfsName(candidate)) candidate else DEFAULT_ROOTFS_NAME
  }

  @JvmStatic
  fun list(context: Context): List<RootfsEntry> = listIn(linuxDir(context))

  @JvmStatic
  fun listIn(linuxDir: File): List<RootfsEntry> =
      synchronized(UbuntuFs.lock) { loadState(linuxDir).entries }

  @JvmStatic
  fun find(context: Context, id: String): RootfsEntry? =
      list(context).firstOrNull { it.id == id || it.name == id }

  @JvmStatic
  fun findByRef(context: Context, idOrName: String): RootfsEntry? {
    val linuxDir = linuxDir(context)
    return listIn(linuxDir).firstOrNull {
      it.id == idOrName ||
          it.name == idOrName ||
          File(it.path.ifBlank { File(linuxDir, it.id).absolutePath }).name == idOrName
    }
  }

  @JvmStatic
  fun activeId(context: Context): String = activeIdIn(linuxDir(context))

  @JvmStatic
  fun activeIdIn(linuxDir: File): String =
      synchronized(UbuntuFs.lock) { loadState(linuxDir).activeId }

  @JvmStatic
  fun setActive(context: Context, id: String): Boolean = setActiveIn(linuxDir(context), id)

  @JvmStatic
  fun setActiveIn(linuxDir: File, id: String): Boolean =
      synchronized(UbuntuFs.lock) {
        val state = loadState(linuxDir)
        val entry = state.entries.firstOrNull { it.id == id } ?: return false
        persist(linuxDir, id, state.entries)
        com.tom.rv2ide.proot.ProotRuntimeSettings.activeRootfsName =
            entryDirName(entry, linuxDir)
        true
      }

  @JvmStatic
  fun activeRootfsName(context: Context): String = activeRootfsNameIn(linuxDir(context))

  @JvmStatic
  fun activeRootfsNameIn(linuxDir: File): String =
      synchronized(UbuntuFs.lock) {
        val state = loadState(linuxDir)
        val active = state.entries.firstOrNull { it.id == state.activeId }
        val name = entryDirName(active, linuxDir)
        com.tom.rv2ide.proot.ProotRuntimeSettings.activeRootfsName = name
        name
      }

  /** 注册（已存在同 id 则覆盖）。 */
  @JvmStatic
  fun register(context: Context, entry: RootfsEntry): Boolean =
      upsertIn(linuxDir(context), entry)

  @JvmStatic
  fun upsert(context: Context, entry: RootfsEntry): Boolean = register(context, entry)

  @JvmStatic
  fun upsertIn(linuxDir: File, entry: RootfsEntry): Boolean =
      synchronized(UbuntuFs.lock) {
        val state = loadState(linuxDir)
        val dir = entry.path.takeIf { it.isNotBlank() }?.let { File(it) } ?: File(linuxDir, entry.id)
        if (!isPathInsideLinuxDir(linuxDir, dir)) return false
        if (!isValidRootfsName(dir.name)) return false
        if (entry.id.isBlank()) return false
        val detected = detectDistroVersion(dir)
        val normalized =
            entry.copy(
                name = entry.name.ifBlank { dir.name },
                distro = entry.distro.ifBlank { detected.first },
                version = entry.version.ifBlank { detected.second },
                path = dir.absolutePath,
                marker = entry.marker.ifBlank { ProotLayout.MARKER },
            )
        val updated = state.entries.filterNot { it.id == normalized.id }.toMutableList()
        updated.add(normalized)
        persist(linuxDir, state.activeId, updated)
        true
      }

  /**
   * 删除注册项并删除其 rootfs 目录。默认拒绝删除当前激活的 rootfs（以及最后一项）；
   * 传 `force = true` 时允许（由 resetRootfs/uninstall 使用），并把激活项回退到默认项或剩余项。
   */
  @JvmStatic
  @JvmOverloads
  fun remove(context: Context, id: String, force: Boolean = false): Boolean =
      removeIn(linuxDir(context), id, force)

  @JvmStatic
  @JvmOverloads
  fun removeIn(linuxDir: File, id: String, force: Boolean = false): Boolean =
      synchronized(UbuntuFs.lock) {
        val state = loadState(linuxDir)
        val entry =
            state.entries.firstOrNull {
              it.id == id || it.name == id || File(it.path.ifBlank { File(linuxDir, it.id).absolutePath }).name == id
            } ?: return false
        val removingActive = entry.id == state.activeId
        if (!force && (removingActive || state.entries.size <= 1)) return false
        val dir = File(entry.path.ifBlank { File(linuxDir, entry.id).absolutePath })
        if (isPathInsideLinuxDir(linuxDir, dir)) {
          UbuntuFs.deleteTreeNoFollow(dir)
        }
        val remaining = state.entries.filterNot { it.id == entry.id }
        val newActive =
            if (!removingActive && remaining.any { it.id == state.activeId }) {
              state.activeId
            } else {
              when {
                remaining.any { it.id == DEFAULT_ID } -> DEFAULT_ID
                remaining.isNotEmpty() -> remaining.first().id
                else -> DEFAULT_ID
              }
            }
        persist(linuxDir, newActive, remaining)
        true
      }

  /** 扫描 `linuxDir` 下已存在的 rootfs 目录并更新注册表。 */
  @JvmStatic
  fun scan(context: Context): List<RootfsEntry> = scanDir(linuxDir(context))

  @JvmStatic
  fun scanDir(linuxDir: File): List<RootfsEntry> =
      synchronized(UbuntuFs.lock) {
        val state = loadState(linuxDir)
        val result = LinkedHashMap<String, RootfsEntry>()
        // 保留目录仍存在的旧条目
        for (entry in state.entries) {
          val dir = File(entry.path.ifBlank { File(linuxDir, entry.id).absolutePath })
          if (dir.isDirectory) result[entry.id] = entry
        }
        val dirs =
            linuxDir
                .listFiles()
                ?.filter { it.isDirectory && !Files.isSymbolicLink(it.toPath()) }
                ?.sortedBy { it.name }
                .orEmpty()
        for (dir in dirs) {
          if (isReservedDirName(dir.name)) continue
          if (!isRootfsLayout(dir)) continue
          val existing = result.values.firstOrNull { sameDir(linuxDir, it, dir) || it.id == dir.name }
          val os = detectDistroVersion(dir)
          val entry =
              when {
                dir.name == DEFAULT_ROOTFS_NAME -> {
                  val base = defaultEntry(linuxDir)
                  existing?.copy(
                      distro = "ubuntu",
                      version = UbuntuBase.VERSION,
                      path = dir.absolutePath,
                      marker = existing.marker.ifBlank { ProotLayout.MARKER },
                  ) ?: base
                }
                existing != null ->
                    existing.copy(
                        distro = os.first.takeIf { it.isNotBlank() && it != "unknown" } ?: existing.distro,
                        version = os.second.takeIf { it.isNotBlank() && it != "unknown" } ?: existing.version,
                        path = dir.absolutePath,
                        marker = existing.marker.ifBlank { ProotLayout.MARKER },
                    )
                else ->
                    RootfsEntry(
                        id = dir.name,
                        name = dir.name,
                        distro = os.first,
                        version = os.second,
                        path = dir.absolutePath,
                        source = "scan",
                        createdAt =
                            dir.lastModified().let { if (it > 0L) it else System.currentTimeMillis() },
                        marker = ProotLayout.MARKER,
                    )
              }
          result[entry.id] = entry
        }
        val defaultDir = File(linuxDir, DEFAULT_ROOTFS_NAME)
        if (defaultDir.isDirectory &&
            result.values.none { it.id == DEFAULT_ID || sameDir(linuxDir, it, defaultDir) }) {
          result[DEFAULT_ID] = defaultEntry(linuxDir)
        }
        val entries = result.values.toList()
        val active =
            when {
              entries.any { it.id == state.activeId } -> state.activeId
              entries.any { it.id == DEFAULT_ID } -> DEFAULT_ID
              entries.isNotEmpty() -> entries.first().id
              else -> DEFAULT_ID
            }
        persist(linuxDir, active, entries)
        entries
      }

  private fun isReservedDirName(name: String): Boolean =
      name in RESERVED_NAMES ||
          name.startsWith(".") ||
          name == ProotLayout.STAGING_NAME ||
          name.startsWith("ubuntu-staging") ||
          name.endsWith("-staging")

  private fun isRootfsLayout(dir: File): Boolean =
      File(dir, "usr/bin").isDirectory && File(dir, ProotLayout.MARKER).isFile

  private fun isPathInsideLinuxDir(linuxDir: File, target: File): Boolean {
    return try {
      val base = linuxDir.canonicalFile.toPath()
      // 两侧都要取 canonical：Android 上 filesDir 走 /data/user/0/...，而 canonical
      // 解析成 /data/data/...；只规范化 linuxDir 会让正常子目录被判成越界。
      val canonical = target.canonicalFile.toPath()
      if (!canonical.startsWith(base) || canonical == base) return false
      // rootfs 必须是 linuxDir 的直接子目录（防止通过路径穿越删到别处）
      canonical.parent == base
    } catch (_: IOException) {
      false
    } catch (_: SecurityException) {
      false
    }
  }

  // ---------- os-release 解析 ----------

  /** 解析 `/etc/os-release` 风格的 `KEY=VALUE` 文本。 */
  @JvmStatic
  fun parseOsRelease(text: String): Map<String, String> {
    val result = LinkedHashMap<String, String>()
    for (rawLine in text.lineSequence()) {
      val line = rawLine.trim()
      if (line.isEmpty() || line.startsWith("#")) continue
      val body = if (line.startsWith("export ")) line.substring(7).trim() else line
      val eq = body.indexOf('=')
      if (eq <= 0) continue
      val key = body.substring(0, eq).trim()
      var value = body.substring(eq + 1).trim()
      if (value.length >= 2 &&
          ((value.startsWith("\"") && value.endsWith("\"")) ||
              (value.startsWith("'") && value.endsWith("'")))) {
        value = value.substring(1, value.length - 1)
      }
      value = value.replace("\\\"", "\"").replace("\\\\", "\\")
      result[key] = value
    }
    return result
  }

  /** 读取 rootfs 的 os-release 文本（`/etc/os-release` 优先，`/usr/lib/os-release` 兜底）。 */
  @JvmStatic
  fun readOsReleaseText(rootfs: File): String? {
    val candidates = listOf(File(rootfs, "etc/os-release"), File(rootfs, "usr/lib/os-release"))
    for (file in candidates) {
      if (file.isFile) {
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
        if (!text.isNullOrBlank()) return text
      }
    }
    return null
  }

  /** 从 rootfs 的 os-release 检测 (distro, version)；无法判断时返回 ("unknown", "unknown")。 */
  @JvmStatic
  fun detectDistroVersion(rootfs: File): Pair<String, String> {
    val text = readOsReleaseText(rootfs) ?: return Pair("unknown", "unknown")
    val fields = parseOsRelease(text)
    val distro =
        fields["ID"]?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: "unknown"
    val version =
        fields["VERSION_ID"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: fields["VERSION"]?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.takeIf { it.isNotEmpty() }
            ?: "unknown"
    return Pair(distro, version)
  }

  /** 构建当前激活 rootfs（或指定 rootfs id/目录名）对应的 [LinuxContainer]。 */
  @JvmStatic
  @JvmOverloads
  fun container(context: Context, rootfsId: String? = null): LinuxContainer {
    val linuxDir = linuxDir(context)
    val name =
        if (rootfsId == null) {
          activeRootfsNameIn(linuxDir)
        } else {
          val entry = findByRef(context, rootfsId)
          when {
            entry != null -> entryDirName(entry, linuxDir)
            isValidRootfsName(rootfsId) -> rootfsId
            else -> DEFAULT_ROOTFS_NAME
          }
        }
    return LinuxContainer(context, null, name, UbuntuRuntimeOptions.noSeccomp(context))
  }
}
