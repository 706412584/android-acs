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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 06 阶段 2：下载目录中的候选模板包列表（下载选择器数据层）。 */
interface DownloadFilesRepository {
  /** 按扩展名列出候选文件，最新修改的在前。 */
  suspend fun list(extension: String): List<DownloadedFile>
}

class DownloadFilesRepositoryImpl(
    private val downloadDir: File,
) : DownloadFilesRepository {

  override suspend fun list(extension: String): List<DownloadedFile> =
      withContext(Dispatchers.IO) {
        addonFilesIn(downloadDir, extension)
            .map { file -> DownloadedFile(file, file.length(), file.lastModified()) }
            // 刚下载的文件排最前，用户最容易找到。
            .sortedByDescending { it.lastModified }
      }
}
