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

/**
 * 主屏命令（[ShortcutContext.MAIN] 上下文）。没有 [MainScreenController] 能力时
 * `isEnabled` 返回 false（例如 MainFragment 尚未附着），不崩溃。
 */
class MainCreateProjectCommand(override val title: String) : MainScreenCommand(COMMAND_ID, title) {
  override fun invoke(controller: MainScreenController) = controller.createProject()

  companion object {
    const val COMMAND_ID = "ide.command.main.createProject"
  }
}

class MainOpenProjectCommand(override val title: String) : MainScreenCommand(COMMAND_ID, title) {
  override fun invoke(controller: MainScreenController) = controller.openProject()

  companion object {
    const val COMMAND_ID = "ide.command.main.openProject"
  }
}

class MainCloneRepositoryCommand(override val title: String) :
    MainScreenCommand(COMMAND_ID, title) {
  override fun invoke(controller: MainScreenController) = controller.cloneRepository()

  companion object {
    const val COMMAND_ID = "ide.command.main.cloneRepository"
  }
}

class MainPreferencesCommand(override val title: String) : MainScreenCommand(COMMAND_ID, title) {
  override fun invoke(controller: MainScreenController) = controller.openPreferences()

  companion object {
    const val COMMAND_ID = "ide.command.main.preferences"
  }
}

/** 主屏命令基类：能力缺失时禁用，避免在非主屏（或无 MainFragment）时崩溃。 */
abstract class MainScreenCommand(
    override val id: String,
    override val title: String,
) : Command {

  protected abstract fun invoke(controller: MainScreenController)

  override fun isEnabled(context: CommandContext, arguments: CommandArguments): Boolean =
      context.capability(MainScreenController::class.java) != null

  override fun run(context: CommandContext, arguments: CommandArguments) {
    context.capability(MainScreenController::class.java)?.let(::invoke)
  }
}
