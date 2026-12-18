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

import com.tom.rv2ide.templates.cgt.catalog.TemplateInstaller
import com.tom.rv2ide.templates.cgt.catalog.TemplatePackageVerifier
import com.tom.rv2ide.templates.impl.zip.TEMPLATE_ARCHIVE_EXTENSION
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

/**
 * 06 阶段 2 非 UI 数据层：模板集合安装/校验/冲突检查（移植自 CoGo `TemplateCollectionRepositoryImpl`，
 * 底层复用 06 阶段 3 的 [TemplateInstaller] / [TemplatePackageVerifier]）。
 */
interface TemplateCollectionRepository {
  data class CollectionInfo(
      val templateNames: List<String>,
  )

  /** 每次成功安装后发出一次，供列表界面刷新（跨 Activity/页面）。 */
  val installs: SharedFlow<Unit>

  /** 解析并校验候选 `.cgt` 归档，不安装。 */
  suspend fun inspectCollection(candidateFile: File): Result<CollectionInfo>

  /** 已安装集合中与 [baseName] 忽略大小写同名的文件名（不含扩展名），无冲突返回 null。 */
  suspend fun findExistingCollision(baseName: String): String?

  /**
   * 把 [candidateFile] 安装为 `<targetBaseName>.cgt`。失败时 [candidateFile] 保持原样以便重试；
   * 成功后才删除它（若它是外部暂存副本）。
   */
  suspend fun installCollection(
      candidateFile: File,
      targetBaseName: String,
      overwrite: Boolean,
  ): Result<Unit>

  /** 模板目录是否可用（目录可创建/可写）。 */
  fun isTemplatesFeatureAvailable(): Boolean
}

class TemplateCollectionRepositoryImpl(
    private val templatesDir: File,
    private val onTemplatesChanged: () -> Unit = {},
) : TemplateCollectionRepository {

  private val _installs =
      MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  override val installs: SharedFlow<Unit> = _installs.asSharedFlow()

  override suspend fun inspectCollection(candidateFile: File): Result<TemplateCollectionRepository.CollectionInfo> =
      withContext(Dispatchers.IO) {
        runCatching {
          val report = TemplatePackageVerifier.validateArchive(candidateFile).getOrThrow()
          require(report.templates.isNotEmpty()) {
            "No valid templates found in archive: ${candidateFile.name}"
          }
          TemplateCollectionRepository.CollectionInfo(
              templateNames = report.templates.map { it.name },
          )
        }.onFailure { exception ->
          if (exception is CancellationException) throw exception
          log.error("Failed to inspect template collection: {}", candidateFile.name, exception)
        }
      }

  override suspend fun findExistingCollision(baseName: String): String? =
      withContext(Dispatchers.IO) {
        try {
          findCollisionFile(templatesDir, baseName)?.nameWithoutExtension
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          log.error("Failed to check for an existing template collection: {}", baseName, e)
          null
        }
      }

  override suspend fun installCollection(
      candidateFile: File,
      targetBaseName: String,
      overwrite: Boolean,
  ): Result<Unit> =
      withContext(Dispatchers.IO) {
        installLock(targetBaseName).withLock {
          runCatching {
            validateBaseName(targetBaseName)
            val existingMatch = findCollisionFile(templatesDir, targetBaseName)
            if (existingMatch != null && !overwrite) {
              throw IllegalStateException(
                  "A template collection named \"$targetBaseName\" already exists",
              )
            }
            // 保留已有文件的大小写，避免出现大小写不同的重复归档。
            val finalBaseName = existingMatch?.nameWithoutExtension ?: targetBaseName
            TemplateInstaller.install(
                candidateFile = candidateFile,
                targetBaseName = finalBaseName,
                templatesDir = templatesDir,
                overwrite = existingMatch != null || overwrite,
                onInstalled = onTemplatesChanged,
            ).getOrThrow()
            if (!candidateFile.delete()) {
              log.warn("Installed but failed to delete source temp file: {}", candidateFile.name)
            }
            _installs.tryEmit(Unit)
            Unit
          }.onFailure { exception ->
            if (exception is CancellationException) throw exception
            log.error("Failed to install template collection: {}", candidateFile.name, exception)
          }
        }
      }

  override fun isTemplatesFeatureAvailable(): Boolean = templatesDir.isDirectory || templatesDir.mkdirs()

  private fun validateBaseName(targetBaseName: String) {
    if (targetBaseName.equals(RESERVED_BASE_NAME, ignoreCase = true)) {
      throw IllegalStateException("\"$targetBaseName\" is a reserved name and cannot be used")
    }
    if (
        targetBaseName.isBlank() ||
            targetBaseName.contains('/') ||
            targetBaseName.contains('\\') ||
            targetBaseName == "." ||
            targetBaseName == ".." ||
            targetBaseName.any { it.isISOControl() }
    ) {
      throw IllegalArgumentException("Invalid template collection name: \"$targetBaseName\"")
    }
  }

  private fun findCollisionFile(dir: File, baseName: String): File? =
      dir.listFiles { file ->
        file.isFile &&
            file.extension.equals(TEMPLATE_ARCHIVE_EXTENSION, ignoreCase = true) &&
            file.nameWithoutExtension.equals(baseName, ignoreCase = true)
      }?.firstOrNull()

  private companion object {
    val log = LoggerFactory.getLogger(TemplateCollectionRepositoryImpl::class.java)

    /** 内置默认模板归档的基名（保留，不能作为用户集合名）。 */
    val RESERVED_BASE_NAME = File(TEMPLATE_CORE_ARCHIVE).nameWithoutExtension

    private val installLocks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()

    private fun installLock(baseName: String): Mutex =
        installLocks.computeIfAbsent(baseName.lowercase()) { Mutex() }
  }
}
