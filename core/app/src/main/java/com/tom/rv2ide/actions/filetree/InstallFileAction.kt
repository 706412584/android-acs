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

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.tom.rv2ide.R
import com.tom.rv2ide.actions.ActionData
import com.tom.rv2ide.actions.markInvisible
import com.tom.rv2ide.actions.requireContext
import com.tom.rv2ide.actions.requireFile
import com.tom.rv2ide.activities.ExternalFileInstallActivity
import com.tom.rv2ide.utils.flashError
import org.slf4j.LoggerFactory
import java.io.File

/**
 * 06 阶段 2：文件树中对 `.cgt` 显示的安装动作，启动 [ExternalFileInstallActivity] 走统一的
 * 校验/冲突/重命名/安装流程。
 */
class InstallFileAction(
  context: Context,
  override val order: Int,
) : BaseFileTreeAction(
    context = context,
    labelRes = R.string.ws_install_template,
    iconRes = R.drawable.ic_add_module,
  ) {
  override val id: String = "ide.editor.fileTree.installTemplate"

  override fun prepare(data: ActionData) {
    super.prepare(data)
    val file = data[File::class.java]
    if (file == null || file.isDirectory || !file.extension.equals("cgt", ignoreCase = true)) {
      markInvisible()
    }
  }

  override suspend fun execAction(data: ActionData) {
    val context = data.requireContext()
    val file = data.requireFile()
    val uri = fileProviderUri(context, file)
    if (uri == null) {
      flashError(R.string.ws_template_invalid_file)
      return
    }
    try {
      val intent =
        Intent(Intent.ACTION_VIEW)
          .setClass(context, ExternalFileInstallActivity::class.java)
          .setData(uri)
          .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      if (context !is Activity) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
      log.warn("Cannot start template install for {}", file.name, e)
      flashError(R.string.ws_template_invalid_file)
    } catch (e: IllegalArgumentException) {
      log.warn("Cannot start template install for {}", file.name, e)
      flashError(R.string.ws_template_invalid_file)
    }
  }

  /**
   * `.fileprovider` 的 `file_paths.xml` 只声明 `external-files-path`；工程目录里的 `.cgt`
   * 不在其根内，因此回落到已配置 root-path 的 `.providers.fileprovider`。
   */
  private fun fileProviderUri(
    context: Context,
    file: File,
  ): Uri? {
    val authorities =
      listOf("${context.packageName}.fileprovider", "${context.packageName}.providers.fileprovider")
    for (authority in authorities) {
      runCatching { FileProvider.getUriForFile(context, authority, file) }
        .getOrNull()
        ?.let {
          return it
        }
    }
    return null
  }

  private companion object {
    val log = LoggerFactory.getLogger(InstallFileAction::class.java)
  }
}
