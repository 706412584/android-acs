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

/**
 * 一次分发中 [Command] 能看到的上下文。
 *
 * @property actionData 分发时的编辑器状态。
 */
class CommandContext(
    val actionData: ActionData,
    private val capabilities: List<Any>,
) {

  /** 返回第一个是 [type] 实例的能力，没有则返回 null。 */
  fun <T : Any> capability(type: Class<T>): T? =
      capabilities.firstOrNull { type.isInstance(it) }?.let(type::cast)

  /** 按构造顺序返回所有是 [type] 实例的能力。 */
  fun <T : Any> capabilities(type: Class<T>): List<T> =
      capabilities.filter { type.isInstance(it) }.map { type.cast(it)!! }
}

/** 返回第一个类型为 [T] 的能力，没有则返回 null。 */
inline fun <reified T : Any> CommandContext.capability(): T? = capability(T::class.java)

/** 按构造顺序返回所有类型为 [T] 的能力。 */
inline fun <reified T : Any> CommandContext.capabilities(): List<T> = capabilities(T::class.java)
