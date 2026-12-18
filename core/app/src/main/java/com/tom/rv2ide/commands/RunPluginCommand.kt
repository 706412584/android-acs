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
import com.tom.rv2ide.actions.commands.CommandArgumentSchema
import com.tom.rv2ide.actions.commands.CommandArguments
import com.tom.rv2ide.actions.commands.CommandContext
import com.tom.rv2ide.actions.commands.CommandParameter
import com.tom.rv2ide.actions.commands.CommandParameterType
import com.tom.rv2ide.shortcuts.PluginKeymapBridge

/**
 * 03 Phase 4：按插件 ID + 菜单项 ID 执行插件动作（可选命令）。
 *
 * <p>插件动作本身也各自注册为 `plugin.<pluginId>.<itemId>` 命令，可直接在
 * `keybindings.json` 里绑定；本命令提供一个稳定的通用入口，用于参数化调用：
 *
 * ```json
 * { "key": "ctrl+alt+p", "command": "ide.command.plugin.run",
 *   "args": { "plugin": "my.plugin", "item": "run" } }
 * ```
 *
 * <p>动作由插件提供，宿主只做查找与调用；执行在主线程（命令分发约定），异常由
 * [PluginKeymapBridge.PluginActionBinding.invoke] 隔离。
 */
class RunPluginCommand : Command {

  override val id: String = COMMAND_ID

  override val title: String = "Run Plugin Action"

  override val argumentSchema: CommandArgumentSchema =
      CommandArgumentSchema(
          listOf(
              CommandParameter("plugin", CommandParameterType.Text, isRequired = true),
              CommandParameter("item", CommandParameterType.Text, isRequired = true),
          ),
      )

  override fun isEnabled(context: CommandContext, arguments: CommandArguments): Boolean {
    val pluginId = arguments.text("plugin") ?: return false
    val itemId = arguments.text("item") ?: return false
    return PluginKeymapBridge.find(pluginId, itemId)?.isCurrentlyEnabled() ?: false
  }

  override fun run(context: CommandContext, arguments: CommandArguments) {
    val pluginId = arguments.text("plugin") ?: return
    val itemId = arguments.text("item") ?: return
    PluginKeymapBridge.invoke(pluginId, itemId)
  }

  companion object {
    const val COMMAND_ID = "ide.command.plugin.run"
  }
}
