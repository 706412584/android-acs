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

import android.view.KeyEvent

/**
 * 一次按键期间按住的修饰键。
 *
 * <p>移植自 CoGo（`appdevforall/CodeOnTheGo`）的 `shortcuts/Keystroke.kt`。
 */
data class KeyModifiers(
    val ctrl: Boolean,
    val shift: Boolean,
    val alt: Boolean,
    val meta: Boolean,
) {
  companion object {
    /** 未按任何修饰键。 */
    val NONE = KeyModifiers(ctrl = false, shift = false, alt = false, meta = false)

    /**
     * 解码 [KeyEvent] 的 metaState。
     *
     * <p>使用位掩码而不是 `KeyEvent` 的方法，以便在纯 JVM 单测中也能运行（android.jar 的方法
     * 在单测里是桩实现）。
     */
    fun fromMetaState(metaState: Int) =
        KeyModifiers(
            ctrl = metaState and KeyEvent.META_CTRL_ON != 0,
            shift = metaState and KeyEvent.META_SHIFT_ON != 0,
            // Android 对 AltGr 也会置 META_ALT_ON，而 AltGr 在不少键盘布局上用于输入字符。
            alt = metaState and KeyEvent.META_ALT_LEFT_ON != 0,
            meta = metaState and KeyEvent.META_META_ON != 0,
        )
  }
}

/** 单次按键：键码加上按住的修饰键。 */
data class Keystroke(
    val keyCode: Int,
    val modifiers: KeyModifiers,
) {
  companion object {
    /** 由 [event] 构造对应的按键。 */
    fun from(event: KeyEvent) = Keystroke(event.keyCode, KeyModifiers.fromMetaState(event.metaState))
  }
}

/** 触发一次绑定的有序、非空按键序列。 */
data class KeySequence(val strokes: List<Keystroke>) {
  init {
    require(strokes.isNotEmpty()) { "A key sequence needs at least one keystroke" }
  }
}
