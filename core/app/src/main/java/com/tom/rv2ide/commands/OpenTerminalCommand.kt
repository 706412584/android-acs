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

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.tom.rv2ide.actions.commands.Command
import com.tom.rv2ide.actions.commands.CommandArguments
import com.tom.rv2ide.actions.commands.CommandContext
import com.tom.rv2ide.actions.getContext
import com.tom.rv2ide.activities.TerminalActivity

/**
 * 打开独立终端界面（ACS 新增，替代未注册的 `ide.editor.sidebar.terminal`）。
 *
 * @property title 人类可读名称。
 */
class OpenTerminalCommand(override val title: String) : Command {

  override val id: String
    get() = ID

  override fun isEnabled(context: CommandContext, arguments: CommandArguments): Boolean =
      context.actionData.getContext() != null

  override fun run(context: CommandContext, arguments: CommandArguments) {
    val ctx = context.actionData.getContext() ?: return
    val intent = Intent(ctx, TerminalActivity::class.java)
    if (ctx !is Activity) {
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    ctx.startActivity(intent)
  }

  companion object {
    /** 键位绑定引用的 ID。 */
    const val ID = "ide.command.openTerminal"
  }
}
