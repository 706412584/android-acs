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

package com.tom.rv2ide.plugins.host

import android.os.Looper
import com.tom.rv2ide.activities.editor.EditorHandlerActivity
import com.tom.rv2ide.utils.EditorPresence
import org.appdevforall.codeonthego.plugins.manager.services.IdeEditorServiceImpl
import java.io.File

/**
 * 编辑器 Activity 存活期间登记进 `PluginManager` 的 [IdeEditorServiceImpl.EditorProvider]。
 *
 * <p>`PluginManager.openProjectRoot()` 用 `editorProvider != null` 判断“编辑器正在显示项目”，
 * 而不是读取关闭项目后仍残留的 `lastOpenedProject`。此前生产路径没有调用
 * `setEditorProvider`，导致插件 Ubuntu 服务在真机上总是得到 `NO_PROJECT`；本对象补上该桥接。
 * 只在主线程访问视图，后台调用返回空值（与接入前一致）。
 */
object PluginEditorProvider : IdeEditorServiceImpl.EditorProvider {
  fun attach() {
    PluginHostRuntime.getManager()?.setEditorProvider(this)
  }

  fun detach() {
    PluginHostRuntime.getManager()?.setEditorProvider(null)
  }

  private fun onMain(): EditorHandlerActivity? = if (Looper.myLooper() == Looper.getMainLooper()) EditorPresence.getLive() else null

  override fun getCurrentFile(): File? = onMain()?.getCurrentEditor()?.file

  override fun getOpenFiles(): List<File> {
    val activity = onMain() ?: return emptyList()
    return activity.editorViewModel.getOpenedFiles().filter { activity.getEditorForFile(it) != null }
  }

  override fun isFileOpen(file: File): Boolean = onMain()?.getEditorForFile(file) != null

  override fun getCurrentSelection(): String? {
    val editor = onMain()?.getCurrentEditor()?.editor ?: return null
    val cursor = editor.cursor
    if (!cursor.isSelected) return ""
    val content = editor.text
    return content.subContent(cursor.leftLine, cursor.leftColumn, cursor.rightLine, cursor.rightColumn).toString()
  }
}
