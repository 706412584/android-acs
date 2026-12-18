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

import com.tom.rv2ide.shortcuts.Keybinding

/**
 * 主屏项目相关快捷键。
 *
 * <p>Phase 1 暂不绑定：ACS 主屏按钮是 `MainScreenAction` 数据类而非 `ActionItem`，主屏命令
 * （`ide.command.main.*`）与默认键位在 Phase 2 补齐。
 */
internal class ProjectsAndSolutionsGroup : ShortcutGroup {

  override fun shortcuts(): List<Keybinding> = emptyList()
}
