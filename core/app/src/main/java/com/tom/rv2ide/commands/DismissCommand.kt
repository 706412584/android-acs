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
import com.tom.rv2ide.actions.commands.CommandArguments
import com.tom.rv2ide.actions.commands.CommandContext
import com.tom.rv2ide.actions.commands.capabilities

/**
 * 按界面给出的顺序关闭第一个正在显示的 [Dismissible]，每次按键只关一个。
 *
 * <p>没有任何东西显示时 disabled，让按键透传给界面自身处理。
 *
 * @property title 人类可读名称。
 */
class DismissCommand(override val title: String) : Command {

  override val id: String
    get() = ID

  override fun isEnabled(context: CommandContext, arguments: CommandArguments): Boolean =
      context.capabilities<Dismissible>().any { it.isShowing }

  override fun run(context: CommandContext, arguments: CommandArguments) {
    context.capabilities<Dismissible>().firstOrNull { it.isShowing }?.dismiss()
  }

  companion object {
    /** 键位绑定引用的 ID。 */
    const val ID = "ide.command.dismiss"
  }
}
