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
package com.tom.rv2ide.shortcuts

import com.tom.rv2ide.shortcuts.groups.FileManagementGroup
import com.tom.rv2ide.shortcuts.groups.MainScreenGroup
import com.tom.rv2ide.shortcuts.groups.ProjectsAndSolutionsGroup
import com.tom.rv2ide.shortcuts.groups.SearchAndReplaceGroup
import com.tom.rv2ide.shortcuts.groups.ShortcutGroup
import com.tom.rv2ide.shortcuts.groups.WindowsAndDisplayGroup

/** 提供 IDE 内置快捷键分组。 */
class ShortcutGroupProvider {

  /** 按绑定进入默认 keymap 的顺序返回所有内置分组。 */
  fun all(): List<ShortcutGroup> =
      listOf(
          ProjectsAndSolutionsGroup(),
          WindowsAndDisplayGroup(),
          FileManagementGroup(),
          SearchAndReplaceGroup(),
          MainScreenGroup(),
      )
}
