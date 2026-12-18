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

import com.tom.rv2ide.actions.commands.Command
import com.tom.rv2ide.actions.commands.CommandArguments
import com.tom.rv2ide.actions.commands.CommandContext
import com.tom.rv2ide.actions.commands.capability
import com.tom.rv2ide.actions.sidebar.FileTreeSidebarAction

/**
 * 打开文件树搜索：先把侧栏切到文件树并打开抽屉，再显示搜索栏。
 *
 * <p>移植自 CoGo 的 `commands/FindFilesCommand.kt`。
 */
class FindFilesCommand(override val title: String) : Command {

  override val id: String
    get() = ID

  override fun isEnabled(context: CommandContext, arguments: CommandArguments): Boolean =
      context.capability<SidebarNavigator>() != null &&
          context.capability<FileSearchController>() != null

  override fun run(context: CommandContext, arguments: CommandArguments) {
    val navigator = context.capability<SidebarNavigator>() ?: return
    val search = context.capability<FileSearchController>() ?: return
    navigator.open(FileTreeSidebarAction.ID)
    search.openSearch()
  }

  companion object {
    /** 键位绑定引用的 ID。 */
    const val ID = "ide.command.fileTree.findFiles"
  }
}
