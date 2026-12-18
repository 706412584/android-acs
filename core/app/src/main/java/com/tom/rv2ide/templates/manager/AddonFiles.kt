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

/** 随 IDE 内置的模板集合归档名（保留名，不展示/不可卸载）。 */
const val TEMPLATE_CORE_ARCHIVE = "core.cgt"

/**
 * 直接位于 [dir]（不含子目录）、扩展名为 [extension]（忽略大小写）的附加包文件。
 *
 * <p>与 CoGo `AddonFiles.kt` 同语义，跳过：
 * - Android 11+ MediaProvider 的占位文件 `.pending-<expiry>-<name>` / `.trashed-<expiry>-<name>`；
 * - 内置 `core.cgt`（大小写不敏感）。
 *
 * 目录不存在或不可读时返回空列表。
 */
internal fun addonFilesIn(
    dir: File,
    extension: String,
): List<File> =
    dir
        .listFiles { file ->
          !MEDIA_STORE_PLACEHOLDER.matches(file.name) &&
              file.extension.equals(extension, ignoreCase = true) &&
              !file.name.equals(TEMPLATE_CORE_ARCHIVE, ignoreCase = true) &&
              file.isFile
        }
        .orEmpty()
        .toList()

// AOSP MediaProvider FileUtils.PATTERN_EXPIRES_FILE: ".%s-%d-%s"
private val MEDIA_STORE_PLACEHOLDER = Regex("""^\.(pending|trashed)-\d+-.+$""", RegexOption.IGNORE_CASE)
