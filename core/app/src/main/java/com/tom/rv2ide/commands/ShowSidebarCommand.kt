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
package com.tom.rv2ide.commands

import com.tom.rv2ide.actions.commands.Command
import com.tom.rv2ide.actions.commands.CommandArgumentSchema
import com.tom.rv2ide.actions.commands.CommandArguments
import com.tom.rv2ide.actions.commands.CommandContext
import com.tom.rv2ide.actions.commands.CommandParameter
import com.tom.rv2ide.actions.commands.CommandParameterType
import com.tom.rv2ide.actions.commands.capability

/**
 * 切换编辑器侧栏到某个目的地：在目标目的地打开，若已经打开在该目的地则关闭。
 *
 * <p>移植自 CoGo 的 `commands/ShowSidebarCommand.kt`。
 *
 * @property title 人类可读名称。
 */
class ShowSidebarCommand(override val title: String) : Command {

  override val id: String
    get() = ID

  override val argumentSchema: CommandArgumentSchema
    get() = SCHEMA

  override fun isEnabled(context: CommandContext, arguments: CommandArguments): Boolean {
    val destination = arguments.text(PARAM_DESTINATION) ?: return false
    return context.capability<SidebarNavigator>()?.hasDestination(destination) == true
  }

  override fun run(context: CommandContext, arguments: CommandArguments) {
    val destination = arguments.text(PARAM_DESTINATION) ?: return
    val navigator = context.capability<SidebarNavigator>() ?: return
    if (navigator.isOpenOn(destination)) {
      navigator.close()
    } else {
      navigator.open(destination)
    }
  }

  companion object {
    /** 键位绑定引用的 ID。 */
    const val ID = "ide.command.sidebar.show"

    /** 指定要显示的侧栏 action ID 的参数名。 */
    const val PARAM_DESTINATION = "destination"

    private val SCHEMA =
        CommandArgumentSchema(
            listOf(
                CommandParameter(PARAM_DESTINATION, CommandParameterType.Text, isRequired = true),
            ),
        )
  }
}
