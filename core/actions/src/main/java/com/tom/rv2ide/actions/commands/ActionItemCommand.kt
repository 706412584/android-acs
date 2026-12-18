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
package com.tom.rv2ide.actions.commands

import com.tom.rv2ide.actions.ActionData
import com.tom.rv2ide.actions.ActionItem

/**
 * 把已有的 [ActionItem] 适配为 [Command]，使键位可以直接绑定 action 而不必为每个 action
 * 手写命令。
 *
 * <p>移植自 CoGo 的 `commands/ActionItemCommand.kt`。
 */
internal class ActionItemCommand(
    private val action: ActionItem,
    private val runner: ActionRunner,
) : Command {

  override val id: String
    get() = action.id

  override val title: String
    get() = action.label

  override val argumentSchema: CommandArgumentSchema
    get() = CommandArgumentSchema.NONE

  override fun isEnabled(context: CommandContext, arguments: CommandArguments): Boolean {
    action.prepare(context.actionData)
    return action.enabled
  }

  override fun run(context: CommandContext, arguments: CommandArguments) {
    runner.run(action, context.actionData)
  }
}

/** 按 ID 查找 [ActionItem]。 */
fun interface ActionLookup {
  /** 返回 [id] 对应的 action，未注册时返回 null。 */
  fun find(id: String): ActionItem?
}

/** 按 actions registry 的方式执行 [ActionItem]。 */
fun interface ActionRunner {
  /** 以 [data] 执行 [action]。 */
  fun run(action: ActionItem, data: ActionData)
}
