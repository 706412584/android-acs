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
package com.tom.rv2ide.templates.manager

import com.tom.rv2ide.templates.TemplateRecipe
import com.tom.rv2ide.templates.cgt.catalog.TemplateInstaller
import com.tom.rv2ide.templates.impl.TemplateWarning
import com.tom.rv2ide.templates.impl.zip.TEMPLATE_ARCHIVE_EXTENSION
import com.tom.rv2ide.templates.impl.zip.ZipTemplateReader
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.slf4j.LoggerFactory

/**
 * 06 阶段 2 非 UI 数据层：模板（`.cgt`）文件仓库（移植自 CoGo `TemplateRepositoryImpl`）。
 *
 * <p>直接操作文件系统（已安装目录 + 下载目录），不经插件权限门禁。列表以归档为单位：
 * 同名（忽略大小写）归档同时存在于两个目录时已安装副本优先；`core.cgt` 不列出。
 */
interface TemplateRepository {
  /** 扫描 [TemplateRepositoryImpl] 的已安装目录与下载目录。 */
  suspend fun listTemplateFiles(): Result<List<CgtFileItem>>

  /** 把下载目录中的 [item] 安装到已安装目录并重载模板；下载目录原文件保留。 */
  suspend fun installTemplate(item: CgtFileItem): Result<Unit>

  /** 从已安装目录删除 [item] 并重载模板（内置 `core.cgt` 拒绝）。 */
  suspend fun uninstallTemplate(item: CgtFileItem): Result<Unit>

  /** 删除下载目录中未安装的 [item]。 */
  suspend fun deleteDownloadFile(item: CgtFileItem): Result<Unit>
}

class TemplateRepositoryImpl(
    private val templatesDir: File,
    private val downloadDir: File,
    private val onTemplatesChanged: () -> Unit = {},
) : TemplateRepository {

  override suspend fun listTemplateFiles(): Result<List<CgtFileItem>> =
      withContext(Dispatchers.IO) {
        try {
          Result.success(scanTemplates())
        } catch (e: CancellationException) {
          throw e
        } catch (e: IOException) {
          log.error("Failed to scan template files", e)
          Result.failure(e)
        } catch (e: SecurityException) {
          log.error("Failed to scan template files", e)
          Result.failure(e)
        }
      }

  private fun scanTemplates(): List<CgtFileItem> {
    val installed = cgtFilesIn(templatesDir).mapNotNull { parseCgtFile(it, installed = true) }
    val installedNames = installed.mapTo(mutableSetOf()) { it.name.lowercase() }
    val downloaded =
        cgtFilesIn(downloadDir)
            .filterNot { it.name.lowercase() in installedNames }
            .mapNotNull { parseCgtFile(it, installed = false) }
    return installed + downloaded
  }

  private fun cgtFilesIn(dir: File): List<File> =
      addonFilesIn(dir, TEMPLATE_ARCHIVE_EXTENSION).sortedBy { it.name }

  private fun parseCgtFile(
      file: File,
      installed: Boolean,
  ): CgtFileItem? {
    val templates =
        try {
          val warnings = mutableListOf<TemplateWarning>()
          ZipTemplateReader.read(file, warnings) { _, _, _, _, _ -> TemplateRecipe { null } }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          log.warn("Failed to parse template archive {}", file.absolutePath, e)
          return null
        }
    if (templates.isEmpty()) return null
    return CgtFileItem(
        file = file,
        name = file.name,
        templates = templates,
        installed = installed,
        provenance =
            if (file.name.startsWith(PLUGIN_CGT_PREFIX)) TemplateProvenance.PLUGIN
            else TemplateProvenance.USER,
        manifestDisplayName = readDisplayName(file),
    )
  }

  private fun readDisplayName(file: File): String? =
      runCatching {
            ZipFile(file).use { zip ->
              val entry = zip.getEntry("templates.json") ?: return@use null
              val text = zip.getInputStream(entry).bufferedReader().use { it.readText() }
              JSONObject(text).optString("displayName").takeIf { it.isNotBlank() }
            }
          }
          .getOrNull()

  override suspend fun installTemplate(item: CgtFileItem): Result<Unit> =
      withContext(Dispatchers.IO) {
        try {
          check(!item.installed) { "'${item.name}' is already installed" }
          val dest = File(templatesDir, item.file.name)
          check(!dest.exists()) { "A template named '${dest.name}' already exists in $templatesDir" }
          copyIntoNewFile(item.file, dest)
          onTemplatesChanged()
          Result.success(Unit)
        } catch (e: CancellationException) {
          throw e
        } catch (e: IOException) {
          log.error("Failed to install template: {}", item.name, e)
          Result.failure(e)
        } catch (e: IllegalStateException) {
          log.error("Failed to install template: {}", item.name, e)
          Result.failure(e)
        }
      }

  /**
   * 复制到尚不存在的 [dest]；写到一半失败（如存储满）删除半截文件，避免留下既不能列出也无法
   * 卸载、还会阻塞重试的截断归档。只删除本次调用创建的目标文件。
   */
  private fun copyIntoNewFile(source: File, dest: File) {
    FileInputStream(source).use { input ->
      val output =
          Files.newOutputStream(
              dest.toPath(),
              StandardOpenOption.CREATE_NEW,
              StandardOpenOption.WRITE,
          )
      try {
        output.use { input.copyTo(it) }
      } catch (e: IOException) {
        dest.delete()
        throw e
      }
    }
  }

  override suspend fun uninstallTemplate(item: CgtFileItem): Result<Unit> =
      withContext(Dispatchers.IO) {
        try {
          check(item.installed) { "'${item.name}' is not installed" }
          check(!item.name.equals(TEMPLATE_CORE_ARCHIVE, ignoreCase = true)) {
            "Cannot uninstall the bundled template"
          }
          if (!item.file.delete()) {
            throw IOException("Failed to delete ${item.file.absolutePath}")
          }
          onTemplatesChanged()
          Result.success(Unit)
        } catch (e: CancellationException) {
          throw e
        } catch (e: IOException) {
          log.error("Failed to uninstall template: {}", item.name, e)
          Result.failure(e)
        } catch (e: IllegalStateException) {
          log.error("Failed to uninstall template: {}", item.name, e)
          Result.failure(e)
        }
      }

  override suspend fun deleteDownloadFile(item: CgtFileItem): Result<Unit> =
      withContext(Dispatchers.IO) {
        try {
          check(!item.installed) { "Cannot delete an installed template; uninstall it first" }
          if (!item.file.delete()) {
            throw IOException("Failed to delete ${item.file.absolutePath}")
          }
          Result.success(Unit)
        } catch (e: CancellationException) {
          throw e
        } catch (e: IOException) {
          log.error("Failed to delete download file: {}", item.name, e)
          Result.failure(e)
        } catch (e: IllegalStateException) {
          log.error("Failed to delete download file: {}", item.name, e)
          Result.failure(e)
        }
      }

  private companion object {
    val log = LoggerFactory.getLogger(TemplateRepositoryImpl::class.java)
    const val PLUGIN_CGT_PREFIX = "plugin_"
  }
}
