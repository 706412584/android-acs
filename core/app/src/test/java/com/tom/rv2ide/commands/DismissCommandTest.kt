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

import android.view.KeyEvent
import com.tom.rv2ide.actions.ActionData
import com.tom.rv2ide.actions.commands.CommandArguments
import com.tom.rv2ide.actions.commands.CommandContext
import com.tom.rv2ide.shortcuts.DefaultKeymap
import com.tom.rv2ide.shortcuts.KeyDispatchRequest
import com.tom.rv2ide.shortcuts.KeyModifiers
import com.tom.rv2ide.shortcuts.KeyShortcutDispatcher
import com.tom.rv2ide.shortcuts.Keymap
import com.tom.rv2ide.shortcuts.Keystroke
import com.tom.rv2ide.shortcuts.ShortcutContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 要求：Esc 只关闭关闭顺序里第一个正在显示的东西；没有东西显示时按键原样透传。
 */
class DismissCommandTest {

  private class FakeDismissible(override var isShowing: Boolean) : Dismissible {
    var dismissals = 0

    override fun dismiss() {
      dismissals++
      isShowing = false
    }
  }

  private val command = DismissCommand(title = "Dismiss")

  private val escape = Keystroke(KeyEvent.KEYCODE_ESCAPE, KeyModifiers.NONE)

  private fun contextWith(capabilities: List<Any>): CommandContext =
      CommandContext(ActionData(), capabilities)

  private fun defaultsDispatcher(): KeyShortcutDispatcher {
    val keymap = Keymap.compose(listOf(DefaultKeymap.layer()))
    return KeyShortcutDispatcher({ keymap }, { id -> command.takeIf { it.id == id } })
  }

  private fun editorRequest(focus: TextFocus) =
      KeyDispatchRequest(
          ShortcutContext.EDITOR,
          hasModal = false,
          focusIsTextInput = focus == TextFocus.TEXT_INPUT,
      )

  private enum class TextFocus {
    TEXT_INPUT,
    OTHER,
  }

  @Test
  fun dismissClosesOnlyFirstShowing() {
    val hidden = FakeDismissible(isShowing = false)
    val first = FakeDismissible(isShowing = true)
    val second = FakeDismissible(isShowing = true)

    command.run(contextWith(listOf(hidden, first, second)), CommandArguments.EMPTY)

    assertEquals(0, hidden.dismissals)
    assertEquals(1, first.dismissals)
    assertEquals(0, second.dismissals)
  }

  @Test
  fun dismissDisabledWhenNothingShowing() {
    val capabilities = listOf(FakeDismissible(isShowing = false), FakeDismissible(isShowing = false))

    assertFalse(command.isEnabled(contextWith(capabilities), CommandArguments.EMPTY))
  }

  @Test
  fun dismissDisabledWithNoDismissibles() {
    assertFalse(command.isEnabled(contextWith(emptyList()), CommandArguments.EMPTY))
  }

  @Test
  fun escapePassesThroughWhenNothingShowing() {
    val hidden = FakeDismissible(isShowing = false)

    val consumed =
        defaultsDispatcher().dispatch(escape, editorRequest(TextFocus.OTHER)) {
          contextWith(listOf(hidden))
        }

    assertFalse(consumed)
    assertEquals(0, hidden.dismissals)
  }

  @Test
  fun escapeWorksInTextInput() {
    val showing = FakeDismissible(isShowing = true)

    val consumed =
        defaultsDispatcher().dispatch(escape, editorRequest(TextFocus.TEXT_INPUT)) {
          contextWith(listOf(showing))
        }

    assertTrue(consumed)
    assertEquals(1, showing.dismissals)
  }
}
