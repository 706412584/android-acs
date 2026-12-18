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
package com.tom.rv2ide.commands

/**
 * 主屏（[com.tom.rv2ide.activities.MainActivity]）的命令能力。
 *
 * <p>Phase 2：主屏按钮是 [com.tom.rv2ide.models.MainScreenAction] 数据类而非 ActionItem，
 * 因此用 Command + `ide.command.main.*` 前缀；实现由 MainActivity 提供，复用 MainFragment
 * 现有方法，不复制点击逻辑。
 */
interface MainScreenController {
  fun createProject()

  fun openProject()

  fun cloneRepository()

  fun openTerminal()

  fun openPreferences()
}
