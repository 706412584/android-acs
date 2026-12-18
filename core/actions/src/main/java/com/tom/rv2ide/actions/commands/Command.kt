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

/**
 * 可被键盘快捷键绑定的操作。
 *
 * <p>命令按 [id] 查找，调用前参数按 [argumentSchema] 校验。
 *
 * <p>移植自 CoGo（`appdevforall/CodeOnTheGo`）的 `commands/Command.kt`。
 */
interface Command {

  /** 键位绑定引用的稳定标识。 */
  val id: String

  /** 人类可读名称。 */
  val title: String

  /** 该命令接受的参数；默认不接受任何参数。 */
  val argumentSchema: CommandArgumentSchema
    get() = CommandArgumentSchema.NONE

  /**
   * 命令当前是否可执行。不得有副作用。
   *
   * @param context 本次分发的上下文。
   * @param arguments 已按 [argumentSchema] 校验过的参数。
   */
  fun isEnabled(context: CommandContext, arguments: CommandArguments): Boolean

  /**
   * 执行命令。在主线程调用，不得阻塞。
   *
   * @param context 本次分发的上下文。
   * @param arguments 已按 [argumentSchema] 校验过的参数。
   */
  fun run(context: CommandContext, arguments: CommandArguments)
}
