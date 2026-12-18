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

import com.tom.rv2ide.actions.ActionItem
import com.tom.rv2ide.actions.ActionsRegistry
import com.tom.rv2ide.actions.internal.DefaultActionsRegistry
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.LoggerFactory

/**
 * 把绑定的 ID 解析为 [Command]：已注册命令优先，否则把同 ID 的已有 action 包装为命令。
 *
 * <p>命令不得占用已属于 action 的 ID，这样插件后注册 action 时不会悄悄改变绑定的语义。
 *
 * @param actions 回退 action 的查找来源。
 * @param runner 包装后的 action 如何执行。
 */
class CommandRegistry(
    private val actions: ActionLookup,
    private val runner: ActionRunner,
) {

  private val commands = ConcurrentHashMap<String, Command>()
  private val reportedShadowedIds = ConcurrentHashMap.newKeySet<String>()

  /**
   * 注册 [command]，同 ID 的旧命令会被替换。
   *
   * @return 若已有 action 占用该 ID，返回 false 且注册表保持不变。
   */
  fun register(command: Command): Boolean {
    if (actions.find(command.id) != null) {
      log.error("Command id collides with an action id: {}", command.id)
      return false
    }
    commands[command.id] = command
    return true
  }

  /** 移除 [id] 对应的命令（若存在）。action 不受影响。 */
  fun unregister(id: String) {
    commands.remove(id)
    reportedShadowedIds.remove(id)
  }

  /**
   * 返回 [id] 对应的已注册命令；否则把同 ID 的 action 包装为命令；都不存在返回 null。
   */
  fun find(id: String): Command? {
    val action = actions.find(id)
    val command = commands[id]
    if (command != null) {
      if (action != null && reportedShadowedIds.add(id)) {
        log.error("Command shadows an action with the same id: {}", id)
      }
      return command
    }
    return action?.let { ActionItemCommand(it, runner) }
  }

  companion object {
    private val log = LoggerFactory.getLogger(CommandRegistry::class.java)

    /** 进程级注册表，以 [ActionsRegistry] 作为 action 回退来源。 */
    val instance: CommandRegistry by lazy {
      CommandRegistry(
          actions =
              ActionLookup { id ->
                val registry = ActionsRegistry.getInstance()
                ActionItem.Location.entries
                    .asSequence()
                    .mapNotNull { registry.findAction(it, id) }
                    .firstOrNull()
              },
          runner =
              ActionRunner { action, data ->
                val registry = ActionsRegistry.getInstance()
                if (registry is DefaultActionsRegistry) {
                  registry.executeAction(action, data)
                } else {
                  log.warn(
                      "ActionsRegistry is not DefaultActionsRegistry, cannot run {}",
                      action.id,
                  )
                }
              },
      )
    }
  }
}
