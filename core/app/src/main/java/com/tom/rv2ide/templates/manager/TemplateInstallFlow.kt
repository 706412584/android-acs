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

import java.io.File

/** `inspectCollection` + 冲突检查后的安装准备结果（不持有 UI/Activity）。 */
internal data class PreparedTemplateInstall(
  val candidate: File,
  val baseName: String,
  val info: TemplateCollectionRepository.CollectionInfo,
  val collision: String?,
  val suggestedBaseName: String?,
)

/**
 * 所有 `.cgt` 安装入口共用：校验归档 → 解析模板集合 → 检查同名冲突 → 给出重命名建议。
 * 调用方随后按 [PreparedTemplateInstall.collision] 走确认或覆盖/重命名流程。
 */
internal suspend fun TemplateCollectionRepository.prepareInstall(
  candidateFile: File,
  rawName: String,
): Result<PreparedTemplateInstall> {
  val baseName =
    TemplateCollectionNaming.normalize(rawName)
      ?: return Result.failure(IllegalArgumentException("Invalid template collection name: \"$rawName\""))
  val inspected = inspectCollection(candidateFile)
  val info = inspected.getOrNull()
  if (info == null) {
    return Result.failure(
      inspected.exceptionOrNull() ?: IllegalStateException("Invalid template archive"),
    )
  }
  val collision = findExistingCollision(baseName)
  val suggestion =
    if (collision != null) {
      TemplateCollectionNaming.suggestUniqueBaseName(baseName) {
        findExistingCollision(it) != null
      }
    } else {
      null
    }
  return Result.success(
    PreparedTemplateInstall(
      candidate = candidateFile,
      baseName = baseName,
      info = info,
      collision = collision,
      suggestedBaseName = suggestion,
    ),
  )
}
