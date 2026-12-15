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
import com.tom.rv2ide.proot.AndroidFileOps
import com.tom.rv2ide.proot.LinuxContainer
import com.tom.rv2ide.proot.ProotLayout
import com.tom.rv2ide.proot.RootfsArchive
import com.tom.rv2ide.proot.RootfsExtractor
import com.tom.rv2ide.proot.RootfsInstaller
import com.tom.rv2ide.proot.UbuntuBase
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 快照文件信息。 */
data class SnapshotInfo(
    val name: String,
    val path: String,
    val size: Long,
    val createdAt: Long,
) {
  fun asFile(): File = File(path)
}

/**
 * rootfs 快照、恢复、克隆、导入/导出与重置。
 *
 * <p>快照存放位置：`filesDir/linux/snapshots/<rootfsName>/<name>.tar.gz`。
 * 所有操作都在同一个同步锁内执行，写入前检查可用空间，并在有容器命令正在执行时拒绝
 * 改动 rootfs 的操作。rootfs 目录名必须是安全目录名（见
 * [UbuntuRootfsRegistry.isValidRootfsName]）。
 */
object UbuntuSnapshotManager {

  private const val SNAPSHOTS_DIR = "snapshots"
  private const val ARCHIVE_SUFFIX = ".tar.gz"
  private const val MIN_FREE_BYTES = 16L * 1024 * 1024

  @JvmStatic
  fun snapshotsDir(context: Context): File =
      File(UbuntuRootfsRegistry.linuxDir(context), SNAPSHOTS_DIR)

  private fun rootfsDir(context: Context, name: String): File =
      File(UbuntuRootfsRegistry.linuxDir(context), name)

  private fun refuseIfRunning(): String? {
    val running = LinuxContainer.activeRunCount
    if (running > 0) {
      return "有 $running 条命令正在 Ubuntu 环境里执行，请等它们结束后再试。"
    }
    val services = com.tom.rv2ide.ubuntu.UbuntuServiceManager.runningCount()
    if (services > 0) {
      return "有 $services 个 Ubuntu 服务正在运行，请先停止服务后再试。"
    }
    return null
  }

  private fun checkFreeSpace(dir: File, required: Long): String? {
    val free = UbuntuFs.freeSpace(dir)
    if (free <= 0L) return null
    return if (free < required) {
      "存储空间不足（需要约 ${UbuntuStorageManager.formatBytes(required)}，可用 ${UbuntuStorageManager.formatBytes(free)}）。"
    } else {
      null
    }
  }

  private fun safeChildOfLinuxDir(linuxDir: File, dir: File): Boolean {
    return try {
      val parent = dir.absoluteFile.parentFile ?: return false
      parent.canonicalFile == linuxDir.canonicalFile && !Files.isSymbolicLink(dir.toPath())
    } catch (_: IOException) {
      false
    }
  }

  /**
   * 为 [rootfsName] 创建快照，返回生成的 tar.gz 文件。失败时抛出 [IOException]。
   */
  @JvmStatic
  @JvmOverloads
  @Throws(IOException::class)
  fun createSnapshot(
      context: Context,
      rootfsName: String = UbuntuRootfsRegistry.activeRootfsName(context),
  ): File =
      synchronized(UbuntuFs.lock) {
        refuseIfRunning()?.let { throw IOException(it) }
        if (!UbuntuRootfsRegistry.isValidRootfsName(rootfsName)) {
          throw IOException("rootfs 名称不合法：$rootfsName")
        }
        val linuxDir = UbuntuRootfsRegistry.linuxDir(context)
        val src = rootfsDir(context, rootfsName)
        if (!src.isDirectory || !safeChildOfLinuxDir(linuxDir, src)) {
          throw IOException("rootfs 不存在：$rootfsName")
        }
        val rootfsBytes = UbuntuFs.directoryBytes(src)
        checkFreeSpace(linuxDir, maxOf(MIN_FREE_BYTES, rootfsBytes / 2))?.let { throw IOException(it) }

        val dir = File(snapshotsDir(context), rootfsName)
        if (!dir.mkdirs() && !dir.isDirectory) {
          throw IOException("无法创建快照目录：${dir.absolutePath}")
        }
        val baseName =
            "snapshot-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        var name = baseName
        var suffix = 1
        while (File(dir, "$name$ARCHIVE_SUFFIX").exists()) {
          name = "$baseName-${++suffix}"
        }
        val target = File(dir, "$name$ARCHIVE_SUFFIX")
        val tmp = File(dir, ".$name.tmp.tar.gz")
        try {
          RootfsArchive.pack(src, tmp, null)
          if (!tmp.isFile || tmp.length() <= 0L) {
            throw IOException("快照打包失败。")
          }
          Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
          UbuntuAuditLog.record(context, "snapshot_create", "rootfs=$rootfsName -> ${target.name}", true)
          target
        } catch (e: IOException) {
          tmp.delete()
          UbuntuAuditLog.record(context, "snapshot_create", "rootfs=$rootfsName failed: ${e.message}", false)
          throw e
        } catch (e: Exception) {
          tmp.delete()
          UbuntuAuditLog.record(context, "snapshot_create", "rootfs=$rootfsName failed: ${e.message}", false)
          throw IOException("快照失败：${e.message ?: e.javaClass.simpleName}", e)
        }
      }

  /** 列出快照；[rootfsName] 为 null 时列出所有 rootfs 的快照。 */
  @JvmStatic
  @JvmOverloads
  fun listSnapshots(context: Context, rootfsName: String? = null): List<SnapshotInfo> {
    if (rootfsName != null && !UbuntuRootfsRegistry.isValidRootfsName(rootfsName)) {
      return emptyList()
    }
    val root = snapshotsDir(context)
    if (!root.isDirectory) return emptyList()
    val dirs =
        if (rootfsName != null) {
          listOf(File(root, rootfsName))
        } else {
          root.listFiles()?.filter { it.isDirectory && !Files.isSymbolicLink(it.toPath()) }.orEmpty()
        }
    val result = ArrayList<SnapshotInfo>()
    for (dir in dirs) {
      if (!dir.isDirectory || Files.isSymbolicLink(dir.toPath())) continue
      for (file in dir.listFiles().orEmpty()) {
        if (!file.isFile || !file.name.endsWith(ARCHIVE_SUFFIX) || file.name.startsWith(".")) continue
        result +=
            SnapshotInfo(
                name = file.name.removeSuffix(ARCHIVE_SUFFIX),
                path = file.absolutePath,
                size = file.length(),
                createdAt = file.lastModified(),
            )
      }
    }
    result.sortWith(compareByDescending<SnapshotInfo> { it.createdAt }.thenBy { it.name })
    return result
  }

  @JvmStatic
  @JvmOverloads
  fun restoreSnapshot(
      context: Context,
      snapshot: SnapshotInfo,
      targetRootfsName: String = UbuntuRootfsRegistry.activeRootfsName(context),
  ): String? = restoreArchive(context, File(snapshot.path), targetRootfsName)

  @JvmStatic
  @JvmOverloads
  fun restoreSnapshot(
      context: Context,
      snapshot: File,
      targetRootfsName: String = UbuntuRootfsRegistry.activeRootfsName(context),
  ): String? = restoreArchive(context, snapshot, targetRootfsName)

  @JvmStatic
  @JvmOverloads
  fun restoreSnapshot(
      context: Context,
      snapshotPath: String,
      targetRootfsName: String = UbuntuRootfsRegistry.activeRootfsName(context),
  ): String? = restoreArchive(context, File(snapshotPath), targetRootfsName)

  private fun restoreArchive(context: Context, archive: File, targetRootfsName: String): String? =
      synchronized(UbuntuFs.lock) {
        refuseIfRunning()?.let { return it }
        if (!UbuntuRootfsRegistry.isValidRootfsName(targetRootfsName)) {
          return "目标 rootfs 名称不合法：$targetRootfsName"
        }
        if (!archive.isFile || !archive.canRead() || Files.isSymbolicLink(archive.toPath())) {
          return "快照文件不存在或不可读：${archive.absolutePath}"
        }
        val linuxDir = UbuntuRootfsRegistry.linuxDir(context)
        val archiveSize = archive.length()
        checkFreeSpace(linuxDir, maxOf(MIN_FREE_BYTES, archiveSize * 3))?.let { return it }
        val target = File(linuxDir, targetRootfsName)
        val nano = System.nanoTime()
        val staging = File(linuxDir, ".restore-staging-$targetRootfsName-$nano")
        if (!staging.mkdirs()) return "无法创建临时解压目录。"
        try {
          RootfsExtractor.extract(archive, staging, AndroidFileOps())
        } catch (e: Exception) {
          UbuntuFs.deleteTreeNoFollow(staging)
          return "还原失败：${e.message ?: e.javaClass.simpleName}"
        }
        // 验证基本布局
        if (!File(staging, "usr/bin").isDirectory && !File(staging, "bin").exists()) {
          UbuntuFs.deleteTreeNoFollow(staging)
          return "快照内容不完整：缺少 usr/bin。"
        }
        // 保留归档里的 marker；缺失时补写（与 registry 版本保持一致）
        val marker = File(staging, ProotLayout.MARKER)
        if (!marker.isFile) {
          val version =
              UbuntuRootfsRegistry.find(context, targetRootfsName)?.version?.takeIf { it.isNotBlank() }
                  ?: UbuntuBase.VERSION
          runCatching { marker.writeText(version) }
        }
        val backup = File(linuxDir, ".restore-backup-$targetRootfsName-$nano")
        var hadTarget = false
        if (target.exists() || Files.isSymbolicLink(target.toPath())) {
          hadTarget = true
          if (!target.renameTo(backup)) {
            UbuntuFs.deleteTreeNoFollow(staging)
            return "无法替换目标 rootfs（旧目录改名失败）。"
          }
        }
        if (!staging.renameTo(target)) {
          var restored = false
          if (hadTarget) {
            restored = backup.renameTo(target)
          }
          UbuntuFs.deleteTreeNoFollow(staging)
          return if (hadTarget && !restored) {
            "无法替换目标 rootfs（新目录改名失败，旧目录备份在：${backup.absolutePath}）"
          } else {
            "无法替换目标 rootfs（新目录改名失败）。"
          }
        }
        if (hadTarget) UbuntuFs.deleteTreeNoFollow(backup)

        val existing =
            UbuntuRootfsRegistry.listIn(linuxDir).firstOrNull {
              it.id == targetRootfsName || File(it.path.ifBlank { File(linuxDir, it.id).absolutePath }).name == targetRootfsName
            }
        if (existing == null) {
          val detected = UbuntuRootfsRegistry.detectDistroVersion(target)
          UbuntuRootfsRegistry.upsertIn(
              linuxDir,
              RootfsEntry(
                  id = targetRootfsName,
                  name = targetRootfsName,
                  distro = detected.first,
                  version = detected.second,
                  path = target.absolutePath,
                  source = "snapshot:${archive.name}",
                  createdAt = System.currentTimeMillis(),
                  marker = ProotLayout.MARKER,
              ),
          )
        }
        UbuntuAuditLog.record(context, "snapshot_restore", "${archive.name} -> $targetRootfsName", true)
        null
      }

  @JvmStatic
  fun deleteSnapshot(context: Context, snapshot: SnapshotInfo): Boolean =
      deleteSnapshot(context, File(snapshot.path))

  @JvmStatic
  fun deleteSnapshot(context: Context, snapshot: File): Boolean =
      synchronized(UbuntuFs.lock) {
        val root = snapshotsDir(context)
        if (!root.isDirectory) return false
        val rootCanonical = runCatching { root.canonicalFile }.getOrNull() ?: return false
        val parentCanonical = runCatching { snapshot.absoluteFile.parentFile?.canonicalFile }.getOrNull()
        if (parentCanonical == null ||
            !(parentCanonical == rootCanonical ||
                parentCanonical.toPath().startsWith(rootCanonical.toPath()))) {
          return false
        }
        val deleted = runCatching { Files.deleteIfExists(snapshot.toPath()) }.getOrDefault(false)
        // 清理空的 rootfs 快照子目录
        val parent = snapshot.absoluteFile.parentFile
        if (parent != null && parent != root && parent.isDirectory) {
          val children = parent.listFiles()
          if (children != null && children.isEmpty()) parent.delete()
        }
        deleted || !snapshot.exists()
      }

  @JvmStatic
  fun deleteSnapshot(context: Context, snapshotPath: String): Boolean =
      deleteSnapshot(context, File(snapshotPath))

  /**
   * 克隆 [sourceId] 对应的 rootfs 到新的目录 [targetName]，并注册到
   * [UbuntuRootfsRegistry]（id 与目录名均为 [targetName]）。
   *
   * @return 成功返回 null；失败返回错误信息
   */
  @JvmStatic
  @JvmOverloads
  fun cloneRootfs(
      context: Context,
      sourceId: String,
      targetName: String,
      distro: String? = null,
      version: String? = null,
  ): String? =
      synchronized(UbuntuFs.lock) {
        refuseIfRunning()?.let { return it }
        if (!UbuntuRootfsRegistry.isValidRootfsName(targetName)) {
          return "目标 rootfs 名称不合法：$targetName"
        }
        val linuxDir = UbuntuRootfsRegistry.linuxDir(context)
        val entries = UbuntuRootfsRegistry.listIn(linuxDir)
        val sourceEntry =
            entries.firstOrNull {
              it.id == sourceId ||
                  it.name == sourceId ||
                  File(it.path.ifBlank { File(linuxDir, it.id).absolutePath }).name == sourceId
            }
        val srcDir =
            sourceEntry?.let { File(it.path.ifBlank { File(linuxDir, it.id).absolutePath }) }
                ?: if (UbuntuRootfsRegistry.isValidRootfsName(sourceId)) {
                  File(linuxDir, sourceId).takeIf { it.isDirectory }
                } else {
                  null
                }
        if (srcDir == null || !srcDir.isDirectory || !safeChildOfLinuxDir(linuxDir, srcDir)) {
          return "源 rootfs 不存在：$sourceId"
        }
        val targetDir = File(linuxDir, targetName)
        if (targetDir.exists() ||
            entries.any { it.id == targetName || File(it.path.ifBlank { File(linuxDir, it.id).absolutePath }).name == targetName }) {
          return "目标 rootfs 已存在：$targetName"
        }
        val sourceBytes = UbuntuFs.directoryBytes(srcDir)
        checkFreeSpace(linuxDir, maxOf(MIN_FREE_BYTES, sourceBytes + 8L * 1024 * 1024))?.let {
          return it
        }
        val nano = System.nanoTime()
        val tmpArchive = File(linuxDir, ".clone-$nano.tar.gz")
        val staging = File(linuxDir, ".clone-staging-$targetName-$nano")
        var createdTarget = false
        try {
          RootfsArchive.pack(srcDir, tmpArchive, null)
          if (!staging.mkdirs()) {
            return "无法创建临时解压目录。"
          }
          RootfsExtractor.extract(tmpArchive, staging, AndroidFileOps())
          val marker = File(staging, ProotLayout.MARKER)
          if (!marker.isFile) {
            val v =
                version?.takeIf { it.isNotBlank() }
                    ?: sourceEntry?.version?.takeIf { it.isNotBlank() }
                    ?: UbuntuBase.VERSION
            runCatching { marker.writeText(v) }
          }
          if (!staging.renameTo(targetDir)) {
            return "目标 rootfs 目录改名失败：$targetName"
          }
          createdTarget = true
          val detected = UbuntuRootfsRegistry.detectDistroVersion(targetDir)
          val entry =
              RootfsEntry(
                  id = targetName,
                  name = targetName,
                  distro =
                      distro?.takeIf { it.isNotBlank() }
                          ?: sourceEntry?.distro?.takeIf { it.isNotBlank() && it != "unknown" }
                          ?: detected.first,
                  version =
                      version?.takeIf { it.isNotBlank() }
                          ?: sourceEntry?.version?.takeIf { it.isNotBlank() && it != "unknown" }
                          ?: detected.second,
                  path = targetDir.absolutePath,
                  source = "clone:${sourceEntry?.id ?: sourceId}",
                  createdAt = System.currentTimeMillis(),
                  marker = ProotLayout.MARKER,
              )
          if (!UbuntuRootfsRegistry.upsertIn(linuxDir, entry)) {
            UbuntuFs.deleteTreeNoFollow(targetDir)
            createdTarget = false
            UbuntuAuditLog.record(
                context, "rootfs_clone", "$sourceId -> $targetName failed: register", false)
            return "注册克隆的 rootfs 失败。"
          }
          UbuntuAuditLog.record(context, "rootfs_clone", "$sourceId -> $targetName", true)
          null
        } catch (e: Exception) {
          if (createdTarget) UbuntuFs.deleteTreeNoFollow(targetDir)
          UbuntuAuditLog.record(
              context, "rootfs_clone", "$sourceId -> $targetName failed: ${e.message}", false)
          "克隆失败：${e.message ?: e.javaClass.simpleName}"
        } finally {
          tmpArchive.delete()
          UbuntuFs.deleteTreeNoFollow(staging)
        }
      }

  /**
   * 重置（删除）指定 rootfs：删除目录并移除注册项。若它当前是激活项，激活项会回退到
   * 默认项或其它剩余项。
   *
   * @return 成功返回 null；失败返回错误信息
   */
  @JvmStatic
  @JvmOverloads
  fun resetRootfs(
      context: Context,
      id: String = UbuntuRootfsRegistry.activeId(context),
  ): String? =
      synchronized(UbuntuFs.lock) {
        refuseIfRunning()?.let { return it }
        val removed = UbuntuRootfsRegistry.remove(context, id, force = true)
        if (!removed) return "未找到 rootfs：$id"
        UbuntuAuditLog.record(context, "rootfs_reset", id, true)
        null
      }

  /**
   * 从归档导入 rootfs：通过 [RootfsInstaller.installFromArchive]（`validateUbuntuLayout=false`）
   * 解压到 [targetName] 目录并注册到 [UbuntuRootfsRegistry]。
   *
   * @return 成功返回 null；失败返回错误信息
   */
  @JvmStatic
  @JvmOverloads
  fun importArchive(
      context: Context,
      archive: File,
      targetName: String,
      distro: String? = null,
      version: String? = null,
  ): String? =
      synchronized(UbuntuFs.lock) {
        refuseIfRunning()?.let { return it }
        if (!UbuntuRootfsRegistry.isValidRootfsName(targetName)) {
          return "目标 rootfs 名称不合法：$targetName"
        }
        if (!archive.isFile || !archive.canRead()) {
          return "归档文件不存在或不可读：${archive.absolutePath}"
        }
        val linuxDir = UbuntuRootfsRegistry.linuxDir(context)
        val entries = UbuntuRootfsRegistry.listIn(linuxDir)
        val targetDir = File(linuxDir, targetName)
        if (targetDir.exists() ||
            entries.any { it.id == targetName || File(it.path.ifBlank { File(linuxDir, it.id).absolutePath }).name == targetName }) {
          return "目标 rootfs 已存在：$targetName"
        }
        checkFreeSpace(linuxDir, maxOf(MIN_FREE_BYTES, archive.length() * 3))?.let { return it }
        val targetContainer =
            LinuxContainer(context, null, targetName, UbuntuRuntimeOptions.noSeccomp(context))
        val error = RootfsInstaller(targetContainer).installFromArchive(archive, null, {}, false)
        if (error != null) {
          return "导入失败：$error"
        }
        val marker = File(targetDir, ProotLayout.MARKER)
        if (!marker.isFile) {
          runCatching {
            marker.writeText(version?.takeIf { it.isNotBlank() } ?: UbuntuBase.VERSION)
          }
        }
        val detected = UbuntuRootfsRegistry.detectDistroVersion(targetDir)
        val entry =
            RootfsEntry(
                id = targetName,
                name = targetName,
                distro = distro?.takeIf { it.isNotBlank() } ?: detected.first,
                version = version?.takeIf { it.isNotBlank() } ?: detected.second,
                path = targetDir.absolutePath,
                source = "import:${archive.name}",
                createdAt = System.currentTimeMillis(),
                marker = ProotLayout.MARKER,
            )
        if (!UbuntuRootfsRegistry.upsertIn(linuxDir, entry)) {
          return "注册导入的 rootfs 失败。"
        }
        UbuntuAuditLog.record(context, "rootfs_import", "${archive.name} -> $targetName", true)
        null
      }

  /**
   * 把指定 rootfs 导出为归档文件。
   *
   * @return 成功返回 null；失败返回错误信息
   */
  @JvmStatic
  fun exportArchive(context: Context, rootfsName: String, destFile: File): String? =
      synchronized(UbuntuFs.lock) {
        refuseIfRunning()?.let { return it }
        if (!UbuntuRootfsRegistry.isValidRootfsName(rootfsName)) {
          return "rootfs 名称不合法：$rootfsName"
        }
        val linuxDir = UbuntuRootfsRegistry.linuxDir(context)
        var src = File(linuxDir, rootfsName)
        if (!src.isDirectory) {
          val entry =
              UbuntuRootfsRegistry.listIn(linuxDir).firstOrNull {
                it.id == rootfsName || it.name == rootfsName
              }
          if (entry != null) {
            src = File(entry.path.ifBlank { File(linuxDir, entry.id).absolutePath })
          }
        }
        if (!src.isDirectory || !safeChildOfLinuxDir(linuxDir, src)) {
          return "rootfs 不存在：$rootfsName"
        }
        val parent = destFile.absoluteFile.parentFile ?: return "目标路径无效。"
        if (!parent.exists() && !parent.mkdirs()) {
          return "无法创建目标目录：${parent.absolutePath}"
        }
        val rootfsBytes = UbuntuFs.directoryBytes(src)
        checkFreeSpace(parent, maxOf(MIN_FREE_BYTES, rootfsBytes / 3))?.let { return it }
        val tmp = File(parent, ".${destFile.name}.tmp-${System.nanoTime()}.tar.gz")
        return try {
          RootfsArchive.pack(src, tmp, null)
          Files.move(tmp.toPath(), destFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
          UbuntuAuditLog.record(
              context, "rootfs_export", "$rootfsName -> ${destFile.absolutePath}", true)
          null
        } catch (e: Exception) {
          tmp.delete()
          UbuntuAuditLog.record(
              context,
              "rootfs_export",
              "$rootfsName -> ${destFile.absolutePath} failed: ${e.message}",
              false,
          )
          "导出失败：${e.message ?: e.javaClass.simpleName}"
        }
      }
}
