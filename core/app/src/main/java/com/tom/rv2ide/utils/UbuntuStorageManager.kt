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
import java.io.File
import java.nio.file.Files
import java.util.Locale

/** Ubuntu 存储占用报告（字节）。 */
data class StorageReport(
    val rootfsBytes: Long,
    val snapshotsBytes: Long,
    val cacheBytes: Long,
    val logsBytes: Long,
    val totalBytes: Long,
    val quotaBytes: Long,
    val overQuota: Boolean,
    val rootfsBreakdown: Map<String, Long>,
)

/**
 * Ubuntu 存储统计、配额与清理。
 *
 * <p>统计不跟随符号链接，硬链接只计一次。配额保存在 `ai_agent_tools` 偏好
 * `ubuntu_storage_quota_bytes`（默认 4 GiB）。
 */
object UbuntuStorageManager {

  private const val PREFS_NAME = "ai_agent_tools"
  const val PREF_KEY_QUOTA = "ubuntu_storage_quota_bytes"
  const val DEFAULT_QUOTA_BYTES: Long = 4L * 1024 * 1024 * 1024

  private fun prefs(context: Context) =
      context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  @JvmStatic
  fun getQuotaBytes(context: Context): Long {
    val p = prefs(context)
    return runCatching { p.getLong(PREF_KEY_QUOTA, DEFAULT_QUOTA_BYTES) }
        .getOrElse {
          runCatching { p.getString(PREF_KEY_QUOTA, null)?.toLongOrNull() }
              .getOrNull()
              ?: DEFAULT_QUOTA_BYTES
        }
  }

  @JvmStatic
  fun setQuotaBytes(context: Context, bytes: Long) {
    prefs(context).edit().putLong(PREF_KEY_QUOTA, bytes.coerceAtLeast(0L)).apply()
  }

  /** 纯文件系统统计（测试用）：不跟随符号链接、硬链接去重。 */
  @JvmStatic fun directoryBytes(file: File): Long = UbuntuFs.directoryBytes(file)

  @JvmStatic
  fun report(context: Context): StorageReport {
    val appContext = context.applicationContext
    val filesDir = appContext.filesDir
    val linuxDir = File(filesDir, "linux")

    // rootfs 目录：注册表项 + linux/ 下的实际 rootfs 目录（去重）
    val rootfsDirs = LinkedHashMap<String, File>()
    for (entry in UbuntuRootfsRegistry.listIn(linuxDir)) {
      val dir = File(entry.path.ifBlank { File(linuxDir, entry.id).absolutePath })
      if (dir.isDirectory && !Files.isSymbolicLink(dir.toPath())) {
        if (!rootfsDirs.containsKey(dir.name)) rootfsDirs[dir.name] = dir
      }
    }
    val defaultDir = File(linuxDir, UbuntuRootfsRegistry.DEFAULT_ROOTFS_NAME)
    if (defaultDir.isDirectory && !rootfsDirs.containsKey(defaultDir.name)) {
      rootfsDirs[defaultDir.name] = defaultDir
    }
    for (child in linuxDir.listFiles().orEmpty()) {
      if (!child.isDirectory || Files.isSymbolicLink(child.toPath())) continue
      if (child.name in NON_ROOTFS_DIRS) continue
      if (child.name.startsWith(".") ||
          child.name.startsWith("ubuntu-staging") ||
          child.name.endsWith("-staging")) continue
      if (rootfsDirs.containsKey(child.name)) continue
      if (File(child, "usr/bin").isDirectory || File(child, ProotLayout.MARKER).isFile) {
        rootfsDirs[child.name] = child
      }
    }

    val breakdown = LinkedHashMap<String, Long>()
    var rootfsBytes = 0L
    for ((name, dir) in rootfsDirs) {
      val bytes = UbuntuFs.directoryBytes(dir)
      breakdown[name] = bytes
      rootfsBytes += bytes
    }

    val snapshotsBytes = UbuntuFs.directoryBytes(File(linuxDir, "snapshots"))
    var cacheBytes = 0L
    for (dir in listOf(File(linuxDir, "cache"), File(filesDir, "ubuntu/cache"))) {
      cacheBytes += UbuntuFs.directoryBytes(dir)
    }
    var logsBytes = 0L
    val audit = UbuntuAuditLog.auditFile(appContext)
    if (audit.isFile) logsBytes += audit.length()
    for (dir in listOf(File(filesDir, "ubuntu/logs"), File(linuxDir, "logs"))) {
      logsBytes += UbuntuFs.directoryBytes(dir)
    }

    val totalBytes = rootfsBytes + snapshotsBytes + cacheBytes + logsBytes
    val quotaBytes = getQuotaBytes(appContext)
    val overQuota = quotaBytes > 0L && totalBytes > quotaBytes
    return StorageReport(
        rootfsBytes = rootfsBytes,
        snapshotsBytes = snapshotsBytes,
        cacheBytes = cacheBytes,
        logsBytes = logsBytes,
        totalBytes = totalBytes,
        quotaBytes = quotaBytes,
        overQuota = overQuota,
        rootfsBreakdown = breakdown,
    )
  }

  @JvmStatic
  @JvmOverloads
  fun isOverQuota(context: Context, additionalBytes: Long = 0L): Boolean {
    val quota = getQuotaBytes(context)
    if (quota <= 0L) return false
    val total = report(context).totalBytes + additionalBytes.coerceAtLeast(0L)
    return total > quota
  }

  /**
   * 清理 rootfs 内的 apt 列表/缓存、/tmp、/var/tmp、/var/log 下的 .log，以及 App 侧的
   * 快照（可选）、缓存目录与日志（可选）。返回近似释放的字节数。
   *
   * <p>容器内的清理通过 `container.runScript` 执行安全命令；如果此时有命令正在容器里
   * 执行，则跳过容器内清理，只清理 App 目录，避免删除运行中进程使用的 /tmp 文件。
   */
  @JvmStatic
  @JvmOverloads
  fun cleanup(
      context: Context,
      clearSnapshots: Boolean = false,
      clearCache: Boolean = true,
      clearLogs: Boolean = true,
  ): Long =
      synchronized(UbuntuFs.lock) {
        val appContext = context.applicationContext
        val filesDir = appContext.filesDir
        val linuxDir = File(filesDir, "linux")
        var freed = 0L

        if (clearSnapshots) {
          freed += UbuntuFs.wipeDirContents(File(linuxDir, "snapshots"))
        }
        if (clearCache) {
          freed += UbuntuFs.wipeDirContents(File(linuxDir, "cache"))
          freed += UbuntuFs.wipeDirContents(File(filesDir, "ubuntu/cache"))
        }
        if (clearLogs) {
          val audit = UbuntuAuditLog.auditFile(appContext)
          if (audit.isFile) freed += audit.length()
          freed += UbuntuFs.wipeDirContents(File(filesDir, "ubuntu/logs"))
          freed += UbuntuFs.wipeDirContents(File(linuxDir, "logs"))
          runCatching { UbuntuAuditLog.clear(appContext) }
        }

        if (LinuxContainer.activeRunCount == 0) {
          val container = UbuntuRootfsRegistry.container(appContext)
          if (container.isProotAvailable && container.isRootfsInstalled) {
            val rootfs = container.rootfs
            val before = rootfsJunkBytes(rootfs)
            val script =
                "rm -rf /var/lib/apt/lists/* /var/cache/apt/archives/*.deb /tmp/* /var/tmp/* /var/log/*.log"
            runCatching { container.runScript(script, timeoutMs = 120_000L) }
            val after = rootfsJunkBytes(rootfs)
            freed += (before - after).coerceAtLeast(0L)
          }
        }
        freed
      }

  private fun rootfsJunkBytes(rootfs: File): Long {
    var total = 0L
    total += UbuntuFs.directoryBytes(File(rootfs, "var/lib/apt/lists"))
    total += UbuntuFs.directoryBytes(File(rootfs, "tmp"))
    total += UbuntuFs.directoryBytes(File(rootfs, "var/tmp"))
    File(rootfs, "var/cache/apt/archives").listFiles()?.forEach { f ->
      if (f.isFile && f.name.endsWith(".deb")) total += f.length()
    }
    File(rootfs, "var/log").listFiles()?.forEach { f ->
      if (f.isFile && f.name.endsWith(".log")) total += f.length()
    }
    return total
  }

  /** 字节数格式化：B / KB / MB / GB / TB（保留一位小数，Locale.US）。 */
  @JvmStatic
  fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    if (bytes < 1024L) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = -1
    while (value >= 1024.0 && index < units.lastIndex) {
      value /= 1024.0
      index++
    }
    return String.format(Locale.US, "%.1f %s", value, units[index])
  }

  private val NON_ROOTFS_DIRS =
      setOf("snapshots", "cache", "libcompat", "logs", ProotLayout.STAGING_NAME)
}
