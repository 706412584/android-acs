/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */

package com.tom.rv2ide.actions.filetree

import android.content.Context
import android.content.Intent
import com.tom.rv2ide.activities.TerminalActivity
import com.tom.rv2ide.actions.ActionData
import com.tom.rv2ide.actions.hasRequiredData
import com.tom.rv2ide.actions.markInvisible
import com.tom.rv2ide.actions.requireFile
import com.tom.rv2ide.resources.R
import com.tom.rv2ide.utils.UbuntuEnvironment
import com.unnamed.b.atv.model.TreeNode
import java.io.File

/**
 * 在独立 Ubuntu（proot）终端中打开当前文件所在目录。
 *
 * <p>只在 Ubuntu 环境已安装、支持当前架构时可见。
 */
class OpenUbuntuTerminalAction(context: Context, override val order: Int) :
    BaseFileTreeAction(
        context = context,
        labelRes = R.string.ubuntu_terminal_open,
        iconRes = R.drawable.ic_terminal,
    ) {

  override val id: String = "ide.editor.fileTree.openUbuntuTerminal"

  override fun prepare(data: ActionData) {
    super.prepare(data)
    val context = data[Context::class.java]
    if (context == null || !UbuntuEnvironment.isInstalled(context)) {
      markInvisible()
      return
    }
    visible = true
    enabled = true
  }

  override suspend fun execAction(data: ActionData) {
    val context = data[Context::class.java] ?: return
    val file = data.requireFile()
    val dir = if (file.isDirectory) file else file.parentFile
    val cwd = runCatching { dir?.canonicalPath }.getOrNull() ?: dir?.absolutePath
    UbuntuTerminalLauncher.open(context, cwd, dir?.name)
  }
}

/** 供文件树/文件浏览器/项目菜单共用的 Ubuntu 终端启动器。 */
object UbuntuTerminalLauncher {

  @JvmStatic
  @JvmOverloads
  fun open(context: Context, cwd: String?, sessionName: String? = null) {
    val intent =
        Intent(context, TerminalActivity::class.java).apply {
          if (!cwd.isNullOrBlank()) {
            putExtra(TerminalActivity.EXTRA_UBUNTU_CWD, cwd)
          }
          if (!sessionName.isNullOrBlank()) {
            putExtra(TerminalActivity.EXTRA_UBUNTU_SESSION_NAME, sessionName)
          }
          if (context !is android.app.Activity) {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          }
        }
    context.startActivity(intent)
  }
}
