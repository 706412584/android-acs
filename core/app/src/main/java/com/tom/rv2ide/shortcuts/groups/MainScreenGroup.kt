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
package com.tom.rv2ide.shortcuts.groups

import android.view.KeyEvent
import com.tom.rv2ide.commands.MainCloneRepositoryCommand
import com.tom.rv2ide.commands.MainCreateProjectCommand
import com.tom.rv2ide.commands.MainOpenProjectCommand
import com.tom.rv2ide.commands.MainPreferencesCommand
import com.tom.rv2ide.commands.OpenTerminalCommand
import com.tom.rv2ide.shortcuts.Keybinding
import com.tom.rv2ide.shortcuts.ShortcutContext

/** 主屏快捷键（Phase 2）：新建/打开/克隆仓库/终端/偏好。 */
internal class MainScreenGroup : ShortcutGroup {
  override fun shortcuts(): List<Keybinding> =
      listOf(
          defaultBinding(
              ctrl(KeyEvent.KEYCODE_N),
              MainCreateProjectCommand.COMMAND_ID,
              ShortcutContext.MAIN,
          ),
          defaultBinding(
              ctrl(KeyEvent.KEYCODE_O),
              MainOpenProjectCommand.COMMAND_ID,
              ShortcutContext.MAIN,
          ),
          defaultBinding(
              ctrlShift(KeyEvent.KEYCODE_O),
              MainCloneRepositoryCommand.COMMAND_ID,
              ShortcutContext.MAIN,
          ),
          defaultBinding(
              alt(KeyEvent.KEYCODE_F12),
              OpenTerminalCommand.ID,
              ShortcutContext.MAIN,
          ),
          defaultBinding(
              ctrlAlt(KeyEvent.KEYCODE_S),
              MainPreferencesCommand.COMMAND_ID,
              ShortcutContext.MAIN,
          ),
      )
}
