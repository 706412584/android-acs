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

import com.tom.rv2ide.templates.android.TemplateRegistry
import com.tom.rv2ide.utils.Environment
import java.io.File
import java.io.FileNotFoundException

/**
 * `.cgt` 归档安装/卸载/更新（06 阶段 3 的运行时部分；Manager UI 属阶段 2 的 UI 工作）。
 *
 * <p>安装流程（与 CoGo `TemplateCollectionRepositoryImpl.installCollection` 同语义）：
 * 校验名字（拒绝保留名 `core`、`..`、路径分隔符）→ 解析归档（[TemplatePackageVerifier.validateArchive]）
 * → 同目录暂存 → 已有文件备份 → `renameTo` 原子替换（失败恢复备份）→ 重载模板注册表。
 *
 * <p>更新只影响后续新建项目，不修改已创建工程。
 */
object TemplateInstaller {

  const val RESERVED_BASE_NAME = "core"
  private const val EXTENSION = ".cgt"

  /**
   * 安装 [candidateFile] 到 [templatesDir]。
   *
   * @param targetBaseName 目标名（纯文件名或带 `.cgt`；路径部分会被丢弃）
   * @param overwrite 已存在同名模板时是否原子替换（更新/重装用）
   */
  @JvmStatic
  @JvmOverloads
  fun install(
      candidateFile: File,
      targetBaseName: String,
      templatesDir: File = Environment.TEMPLATES_DIR ?: File("/tmp/acs-templates"),
      overwrite: Boolean = false,
      onInstalled: () -> Unit = { TemplateRegistry.reloadExternal() },
  ): Result<File> =
      runCatching {
        val base =
            TemplatePackageVerifier.sanitizeBaseName(targetBaseName)
                ?: throw IllegalArgumentException("Invalid template name '$targetBaseName'")
        check(!base.equals(RESERVED_BASE_NAME, ignoreCase = true)) {
          "Template name '${RESERVED_BASE_NAME}' is reserved"
        }
        TemplatePackageVerifier.validateArchive(candidateFile).getOrThrow()
        templatesDir.mkdirs()
        val fileName = if (base.endsWith(EXTENSION, ignoreCase = true)) base else base + EXTENSION
        val target = File(templatesDir, fileName)
        check(!target.exists() || overwrite) { "Template '${target.name}' is already installed" }
        val stamp = System.nanoTime()
        val staging = File(templatesDir, ".staging-$stamp-$fileName")
        val backup = File(templatesDir, ".backup-$stamp-$fileName")
        var backedUp = false
        try {
          candidateFile.inputStream().use { input ->
            staging.outputStream().use { output -> input.copyTo(output) }
          }
          if (target.exists()) {
            check(target.renameTo(backup)) { "Cannot back up existing template '${target.name}'" }
            backedUp = true
          }
          if (!staging.renameTo(target)) {
            if (backedUp) backup.renameTo(target)
            throw IllegalStateException("Cannot move template into place at '${target.absolutePath}'")
          }
          backup.delete()
          onInstalled()
          target
        } finally {
          if (staging.exists()) staging.delete()
          if (backup.exists() && target.exists()) backup.delete()
        }
      }

  /** 卸载 [file]（保留名 `core` 拒绝卸载）。 */
  @JvmStatic
  @JvmOverloads
  fun uninstall(
      file: File,
      onUninstalled: () -> Unit = { TemplateRegistry.reloadExternal() },
  ): Result<Unit> =
      runCatching {
        val base = file.name.removeSuffix(EXTENSION)
        require(!base.equals(RESERVED_BASE_NAME, ignoreCase = true)) {
          "Template '${RESERVED_BASE_NAME}' cannot be uninstalled"
        }
        if (!file.isFile) throw FileNotFoundException("Template '${file.name}' not found")
        check(file.delete()) { "Cannot delete template '${file.name}'" }
        onUninstalled()
      }

  /** 已安装归档里第一个模板的版本号（读不到返回 null）。 */
  @JvmStatic
  fun installedVersion(installedFile: File): String? =
      runCatching {
            TemplatePackageVerifier.validateArchive(installedFile).getOrThrow()
                .templates
                .firstOrNull()
                ?.version
          }
          .getOrNull()

  /** 目录里的 [entry] 是否比已安装的 [installedFile] 更新（或尚未安装）。 */
  @JvmStatic
  fun isUpdateAvailable(
      installedFile: File,
      entry: TemplateCatalogEntry,
  ): Boolean =
      !installedFile.isFile ||
          TemplateVersion.isUpdateAvailable(installedVersion(installedFile), entry.version)
}
