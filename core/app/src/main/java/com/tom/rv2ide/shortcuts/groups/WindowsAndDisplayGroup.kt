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
import com.tom.rv2ide.actions.sidebar.FileTreeSidebarAction
import com.tom.rv2ide.actions.sidebar.PreferencesSidebarAction
import com.tom.rv2ide.commands.DismissCommand
import com.tom.rv2ide.commands.OpenKeymapFileCommand
import com.tom.rv2ide.commands.OpenTerminalCommand
import com.tom.rv2ide.commands.ShowBottomPanelCommand
import com.tom.rv2ide.commands.ShowSidebarCommand
import com.tom.rv2ide.shortcuts.Keybinding
import com.tom.rv2ide.shortcuts.ShortcutContext

/**
 * 窗口与显示相关快捷键。
 *
 * <p>不含 sora-editor 的文本编辑键（Ctrl+A/C/V/X/Z/Y/Space 等），避免抢占编辑器行为。
 */
internal class WindowsAndDisplayGroup : ShortcutGroup {

  override fun shortcuts(): List<Keybinding> =
      listOf(
          defaultBinding(alt(KeyEvent.KEYCODE_F12), OpenTerminalCommand.ID, ShortcutContext.EDITOR),
          defaultBinding(
              ctrlAlt(KeyEvent.KEYCODE_S),
              PreferencesSidebarAction.ID,
              ShortcutContext.EDITOR,
          ),
          editorCommandBinding(
              alt(KeyEvent.KEYCODE_1),
              ShowSidebarCommand.ID,
              mapOf(ShowSidebarCommand.PARAM_DESTINATION to FileTreeSidebarAction.ID),
          ),
          editorCommandBinding(
              // Android Studio 的 Run 窗口是 Alt+4，构建输出在那里显示。
              alt(KeyEvent.KEYCODE_4),
              ShowBottomPanelCommand.ID,
              mapOf(ShowBottomPanelCommand.PARAM_TAB to "buildOutput"),
          ),
          editorCommandBinding(unmodified(KeyEvent.KEYCODE_ESCAPE), DismissCommand.ID, emptyMap()),
          editorCommandBinding(
              ctrlShift(KeyEvent.KEYCODE_COMMA),
              OpenKeymapFileCommand.ID,
              emptyMap(),
          ),
      )
}
