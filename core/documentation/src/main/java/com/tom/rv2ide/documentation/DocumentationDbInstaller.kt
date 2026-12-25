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
package com.tom.rv2ide.documentation

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.tom.rv2ide.utils.Environment
import java.io.File
import java.security.MessageDigest
import org.slf4j.LoggerFactory

/**
 * 离线文档数据库安装器（04 Phase 1/3）。
 *
 * <p>从 APK 资产 `data/common/docdb/documentation.db` 幂等安装到 [Environment.DOC_DB]：
 * 先复制到 `.tmp`、打开校验完整性/版本（major <= 3），再原子改名；仅当 seed 版本更高
 * 或目标缺失时覆盖，不降级（修复 CoGo「更新 App 不替换」的问题）。
 *
 * <p>Phase 3 新增 [installPackage]：安装下载好的内容包（sha256 校验 + 完整性 + 版本比较 +
 * 原子替换 + 不降级）；版本相同时用 `LastChange('wholedb').changeTime` 决定是否为同版本
 * 内容修订。
 */
object DocumentationDbInstaller {

  private const val SEED_ASSET = "data/common/docdb/documentation.db"
  private const val MAX_SUPPORTED_MAJOR = 3
  private val log = LoggerFactory.getLogger(DocumentationDbInstaller::class.java)

  /** 内容包来源（日志/诊断用）。 */
  enum class Source {
    BUNDLED,
    DOWNLOADED,
    DEBUG_OVERRIDE,
    PLUGIN,
  }

  /** [InstallResult] 的结果分类；UI 据此给出「已安装 / 已是最新 / 失败」的明确反馈。 */
  enum class InstallStatus {
    INSTALLED,
    UP_TO_DATE,
    DOWNLOAD_FAILED,
    VERIFY_FAILED,
    INSTALL_FAILED,
  }

  /** [installPackage] 的结果。 */
  data class InstallResult(
      val installed: Boolean,
      val version: String?,
      val message: String? = null,
      val status: InstallStatus =
          if (installed) InstallStatus.INSTALLED else InstallStatus.INSTALL_FAILED,
  )

  @Volatile private var installed = false

  /** 确保数据库已安装；返回目标文件（失败时返回 null）。 */
  @JvmStatic
  @JvmOverloads
  fun ensureInstalled(
      context: Context,
      target: File? = Environment.DOC_DB,
  ): File? {
    val dest = target ?: return null
    if (installed && dest.isFile && dest.length() > 0) return dest
    synchronized(this) {
      if (installed && dest.isFile && dest.length() > 0) return dest
      return try {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".tmp")
        if (tmp.exists()) tmp.delete()
        context.assets.open(SEED_ASSET).use { input ->
          tmp.outputStream().use { output -> input.copyTo(output) }
        }
        val result = installValidated(tmp, dest, expectedSha256 = null, source = Source.BUNDLED)
        if (tmp.exists()) tmp.delete()
        if (!result.installed && !dest.isFile) {
          // Validation failed for a fresh install: nothing usable left behind.
          return null
        }
        installed = true
        dest
      } catch (e: Throwable) {
        log.warn("Failed to install documentation.db", e)
        null
      }
    }
  }

  /**
   * 安装一个已下载的内容包到 [target]（04 Phase 3）。
   *
   * 校验顺序：sha256（若给定）→ 可打开 + 完整性 → 版本支持（major <= 3）→ 不降级
   * （候选更低拒绝；相同版本时按 `LastChange('wholedb').changeTime` 判是否更新）→
   * 同目录临时文件 + 原子改名。
   */
  @JvmStatic
  @JvmOverloads
  fun installPackage(
      packageFile: File,
      target: File? = Environment.DOC_DB,
      expectedSha256: String? = null,
      source: Source = Source.DOWNLOADED,
  ): InstallResult {
    val dest = target ?: return InstallResult(false, null, "Documentation database target is not set")
    if (!packageFile.isFile || packageFile.length() == 0L) {
      return InstallResult(false, null, "Content package '${packageFile.name}' is missing or empty")
    }
    synchronized(this) {
      return try {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".pkg.tmp")
        if (tmp.exists()) tmp.delete()
        packageFile.inputStream().use { input ->
          tmp.outputStream().use { output -> input.copyTo(output) }
        }
        val result = installValidated(tmp, dest, expectedSha256, source)
        if (!result.installed) tmp.delete()
        if (result.installed) installed = true
        result
      } catch (e: Throwable) {
        log.warn("Failed to install documentation content package", e)
        InstallResult(false, null, e.message ?: "Install failed")
      }
    }
  }

  /** 已安装库的版本字符串（"major.minor.patch"），不可读时返回 null。 */
  @JvmStatic
  @JvmOverloads
  fun installedVersion(file: File? = Environment.DOC_DB): String? =
      file?.takeIf { it.isFile }?.let(::readVersion)

  /** 比较两个 "major.minor.patch" 版本字符串。 */
  @JvmStatic
  fun compareVersions(
      a: String,
      b: String,
  ): Int {
    val pa = a.split('.').map { it.toIntOrNull() ?: 0 }
    val pb = b.split('.').map { it.toIntOrNull() ?: 0 }
    for (i in 0 until maxOf(pa.size, pb.size)) {
      val diff = (pa.getOrNull(i) ?: 0) - (pb.getOrNull(i) ?: 0)
      if (diff != 0) return diff
    }
    return 0
  }

  /** [file] 的 SHA-256（小写十六进制）。 */
  @JvmStatic
  fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
      val buffer = ByteArray(64 * 1024)
      while (true) {
        val read = input.read(buffer)
        if (read <= 0) break
        digest.update(buffer, 0, read)
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }

  /**
   * 校验 [candidate] 并（必要时）原子替换 [dest]。调用方持有锁。
   *
   * @return `installed=false` 表示按版本策略跳过（保留现有库）
   */
  private fun installValidated(
      candidate: File,
      dest: File,
      expectedSha256: String?,
      source: Source,
  ): InstallResult {
    if (expectedSha256 != null) {
      val actual = sha256Hex(candidate)
      if (!actual.equals(expectedSha256, ignoreCase = true)) {
        log.warn(
            "Documentation package sha256 mismatch: expected {}, got {}", expectedSha256, actual)
        return InstallResult(false, null, "sha256 mismatch", InstallStatus.VERIFY_FAILED)
      }
    }
    val candidateVersion =
        readVersion(candidate)
            ?: return InstallResult(
                false, null, "Invalid database or unsupported version", InstallStatus.VERIFY_FAILED)
    if (!integrityOk(candidate)) {
      return InstallResult(false, null, "Integrity check failed", InstallStatus.VERIFY_FAILED)
    }
    val currentVersion = if (dest.isFile && dest.length() > 0) readVersion(dest) else null
    if (currentVersion != null) {
      val cmp = compareVersions(currentVersion, candidateVersion)
      if (cmp > 0) {
        log.info(
            "Documentation package {} is older than installed {}; skipping", candidateVersion, currentVersion)
        return InstallResult(
            false,
            currentVersion,
            "Candidate is older than the installed database",
            InstallStatus.UP_TO_DATE)
      }
      if (cmp == 0) {
        val candidateChange = readWholeDbChangeTime(candidate)
        val currentChange = readWholeDbChangeTime(dest)
        if (candidateChange == null || currentChange == null || candidateChange <= currentChange) {
          log.info(
              "Documentation package {} is not newer than installed {}; skipping",
              candidateVersion,
              currentVersion)
          return InstallResult(
              false,
              currentVersion,
              "Not newer than the installed database",
              InstallStatus.UP_TO_DATE)
        }
      }
    }
    if (dest.exists() && !dest.delete()) {
      return InstallResult(false, null, "Cannot replace existing database")
    }
    if (!candidate.renameTo(dest)) {
      return InstallResult(false, null, "Cannot move database into place")
    }
    log.info("Installed documentation.db {} ({}) -> {}", candidateVersion, source, dest.absolutePath)
    return InstallResult(true, candidateVersion)
  }

  private fun readVersion(file: File): String? =
      runCatching {
        SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use {
            db ->
          db.rawQuery(
                  "SELECT major, minor, patch FROM DocumentationDatabaseVersion ORDER BY changeTime DESC, rowid DESC LIMIT 1",
                  null)
              .use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val major = cursor.getInt(0)
                if (major > MAX_SUPPORTED_MAJOR) return@use null
                "${major}.${cursor.getInt(1)}.${cursor.getInt(2)}"
              }
        }
      }.getOrNull()

  private fun readWholeDbChangeTime(file: File): String? =
      runCatching {
        SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use {
            db ->
          db.rawQuery(
                  "SELECT changeTime FROM LastChange WHERE documentationSet = 'wholedb' LIMIT 1",
                  null)
              .use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        }
      }.getOrNull()

  private fun integrityOk(file: File): Boolean =
      runCatching {
        SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use {
            db ->
          db.rawQuery("PRAGMA integrity_check", null).use { cursor ->
            cursor.moveToFirst() && cursor.getString(0).equals("ok", ignoreCase = true)
          }
        }
      }.getOrDefault(false)
}
