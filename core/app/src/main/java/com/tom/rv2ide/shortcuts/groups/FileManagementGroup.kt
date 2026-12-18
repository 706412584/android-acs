/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */
package com.tom.rv2ide.shortcuts.groups

import android.view.KeyEvent
import com.tom.rv2ide.actions.file.CloseFileAction
import com.tom.rv2ide.actions.file.SaveFileAction
import com.tom.rv2ide.shortcuts.Keybinding
import com.tom.rv2ide.shortcuts.ShortcutContext

/** 文件管理快捷键（Ctrl+S 保存全部、Ctrl+F4 关闭当前文件）。 */
internal class FileManagementGroup : ShortcutGroup {

  override fun shortcuts(): List<Keybinding> =
      listOf(
          defaultBinding(ctrl(KeyEvent.KEYCODE_S), SaveFileAction.ID, ShortcutContext.EDITOR),
          defaultBinding(ctrl(KeyEvent.KEYCODE_F4), CloseFileAction.ID, ShortcutContext.EDITOR),
      )
}
