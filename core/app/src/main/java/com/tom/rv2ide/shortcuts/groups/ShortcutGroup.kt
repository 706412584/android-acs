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
package com.tom.rv2ide.shortcuts.groups

import com.tom.rv2ide.shortcuts.KeyModifiers
import com.tom.rv2ide.shortcuts.KeySequence
import com.tom.rv2ide.shortcuts.Keybinding
import com.tom.rv2ide.shortcuts.Keystroke
import com.tom.rv2ide.shortcuts.ShortcutContext

/** 按主题划分的一组内置键位，例如文件管理或搜索。 */
interface ShortcutGroup {

  /** 返回该分组贡献给默认 keymap 的绑定。 */
  fun shortcuts(): List<Keybinding>
}

internal fun unmodified(keyCode: Int): Keystroke =
    Keystroke(keyCode, KeyModifiers(ctrl = false, shift = false, alt = false, meta = false))

internal fun alt(keyCode: Int): Keystroke =
    Keystroke(keyCode, KeyModifiers(ctrl = false, shift = false, alt = true, meta = false))

internal fun ctrl(keyCode: Int): Keystroke =
    Keystroke(keyCode, KeyModifiers(ctrl = true, shift = false, alt = false, meta = false))

internal fun ctrlShift(keyCode: Int): Keystroke =
    Keystroke(keyCode, KeyModifiers(ctrl = true, shift = true, alt = false, meta = false))

internal fun ctrlAlt(keyCode: Int): Keystroke =
    Keystroke(keyCode, KeyModifiers(ctrl = true, shift = false, alt = true, meta = false))

/** 把 [stroke] 绑定到 [target]（上下文 [context]）的内置绑定；内置绑定不在文本输入框里触发。 */
internal fun defaultBinding(
    stroke: Keystroke,
    target: String,
    context: ShortcutContext,
): Keybinding =
    Keybinding(
        sequence = KeySequence(listOf(stroke)),
        target = target,
        rawArguments = emptyMap(),
        contexts = setOf(context),
        firesInTextInput = false,
    )

/**
 * 把 [stroke] 绑定到带 [arguments] 的编辑器命令 [target] 的内置绑定。
 *
 * <p>与 [defaultBinding] 不同，它在文本输入框有焦点时仍然触发，以便从搜索框也能触达命令。
 */
internal fun editorCommandBinding(
    stroke: Keystroke,
    target: String,
    arguments: Map<String, Any?>,
): Keybinding =
    Keybinding(
        sequence = KeySequence(listOf(stroke)),
        target = target,
        rawArguments = arguments,
        contexts = setOf(ShortcutContext.EDITOR),
        firesInTextInput = true,
    )
