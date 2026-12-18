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
import com.tom.rv2ide.actions.etc.FindInFileAction
import com.tom.rv2ide.actions.etc.FindInProjectAction
import com.tom.rv2ide.commands.FindFilesCommand
import com.tom.rv2ide.shortcuts.Keybinding
import com.tom.rv2ide.shortcuts.ShortcutContext

/**
 * 搜索与替换快捷键。
 *
 * <p>ACS 没有 `ide.editor.replace.inProject`，也不设 Ctrl+Shift+R；文件树搜索（Ctrl+Shift+N）
 * 在 Phase 3 接入。
 */
internal class SearchAndReplaceGroup : ShortcutGroup {

  override fun shortcuts(): List<Keybinding> =
      listOf(
          defaultBinding(
              ctrlShift(KeyEvent.KEYCODE_F),
              FindInProjectAction.ID,
              ShortcutContext.EDITOR,
          ),
          defaultBinding(ctrl(KeyEvent.KEYCODE_F), FindInFileAction.ID, ShortcutContext.EDITOR),
          editorCommandBinding(ctrlShift(KeyEvent.KEYCODE_N), FindFilesCommand.ID, emptyMap()),
      )
}
