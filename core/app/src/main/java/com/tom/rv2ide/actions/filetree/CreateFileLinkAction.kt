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
package com.tom.rv2ide.actions.filetree

import android.content.Context
import com.blankj.utilcode.util.ClipboardUtils
import com.tom.rv2ide.actions.ActionData
import com.tom.rv2ide.actions.file.projectRelativePathOrNull
import com.tom.rv2ide.actions.markInvisible
import com.tom.rv2ide.deeplink.DeepLinkRequest
import com.tom.rv2ide.deeplink.projectsRoot
import com.tom.rv2ide.projects.IProjectManager
import com.tom.rv2ide.resources.R
import com.tom.rv2ide.utils.deepLinkTargetOfOpenProjectWithoutIo
import com.tom.rv2ide.utils.flashError
import com.tom.rv2ide.utils.flashSuccess
import java.io.File

/**
 * 文件树上下文菜单的「创建链接」：为选中文件复制规范深链（不含行列）。
 *
 * <p>与 [com.tom.rv2ide.actions.file.CreateLinkAction] 共用 [DeepLinkRequest.buildUrl] 与
 * 可链接性判定；不可链接时在 `prepare` 中隐藏而非点击后失败。
 */
class CreateFileLinkAction(context: Context, override val order: Int) :
    BaseFileTreeAction(context, labelRes = R.string.action_create_link, iconRes = R.drawable.ic_copy) {

  override val id: String = ID

  override fun prepare(data: ActionData) {
    super.prepare(data)
    if (!visible) return
    if (urlFor(data) == null) {
      markInvisible()
    }
  }

  override suspend fun execAction(data: ActionData) {
    val url = urlFor(data)
    if (url == null) {
      flashError(R.string.msg_deeplink_cannot_create)
      return
    }
    ClipboardUtils.copyText("[AndroidIDE-ACS] Link", url)
    flashSuccess(R.string.msg_deeplink_copied)
  }

  private fun urlFor(data: ActionData) = data[File::class.java]?.let { urlForFile(it) }

  companion object {
    const val ID = "ide.editor.fileTree.createLink"

    internal fun urlForFile(file: File): String? {
      val projectDir = IProjectManager.getInstance().projectDirOrNull ?: return null
      if (!DeepLinkRequest.isLinkableProjectName(projectDir.name)) return null
      val relativePath = projectRelativePathOrNull(projectDir, file) ?: return null
      val root = runCatching { projectsRoot() }.getOrNull() ?: return null
      if (deepLinkTargetOfOpenProjectWithoutIo(projectDir.absolutePath, projectDir.name, root) != true) {
        return null
      }
      return DeepLinkRequest.buildUrl(projectName = projectDir.name, filePath = relativePath)
    }
  }
}
