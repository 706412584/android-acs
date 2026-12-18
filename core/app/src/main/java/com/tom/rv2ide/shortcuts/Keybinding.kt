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
package com.tom.rv2ide.shortcuts

/**
 * 把 [KeySequence] 绑定到命令。
 *
 * @property sequence 触发该绑定的按键。
 * @property target 要执行的命令 ID。
 * @property rawArguments 传给命令的未校验参数。
 * @property contexts 该绑定可触发的上下文。
 * @property firesInTextInput 文本输入框有焦点时是否仍然触发。
 */
data class Keybinding(
    val sequence: KeySequence,
    val target: String,
    val rawArguments: Map<String, Any?>,
    val contexts: Set<ShortcutContext>,
    val firesInTextInput: Boolean,
)
