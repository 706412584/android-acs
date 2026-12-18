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
import com.tom.rv2ide.actions.etc.FindInFileAction
import com.tom.rv2ide.actions.etc.FindInProjectAction
import com.tom.rv2ide.actions.file.CloseFileAction
import com.tom.rv2ide.actions.file.SaveFileAction
import com.tom.rv2ide.actions.sidebar.FileTreeSidebarAction
import com.tom.rv2ide.actions.sidebar.PreferencesSidebarAction
import com.tom.rv2ide.commands.DismissCommand
import com.tom.rv2ide.commands.FindFilesCommand
import com.tom.rv2ide.commands.MainCloneRepositoryCommand
import com.tom.rv2ide.commands.MainCreateProjectCommand
import com.tom.rv2ide.commands.MainOpenProjectCommand
import com.tom.rv2ide.commands.MainPreferencesCommand
import com.tom.rv2ide.commands.OpenKeymapFileCommand
import com.tom.rv2ide.commands.OpenTerminalCommand
import com.tom.rv2ide.commands.ShowBottomPanelCommand
import com.tom.rv2ide.commands.ShowSidebarCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 要求：ACS 的 Phase 1 内置键位与设计表一致；命令类绑定带正确参数并在文本输入框里也能触发，
 * 普通 action 绑定不触发；默认键位不含 sora-editor 的文本编辑键。
 */
class DefaultShortcutsTest {

  private data class DefaultShortcut(
      val context: ShortcutContext,
      val stroke: Keystroke,
      val target: String,
  )

  private fun ctrl(keyCode: Int) =
      Keystroke(keyCode, KeyModifiers(ctrl = true, shift = false, alt = false, meta = false))

  private fun ctrlShift(keyCode: Int) =
      Keystroke(keyCode, KeyModifiers(ctrl = true, shift = true, alt = false, meta = false))

  private fun alt(keyCode: Int) =
      Keystroke(keyCode, KeyModifiers(ctrl = false, shift = false, alt = true, meta = false))

  private fun ctrlAlt(keyCode: Int) =
      Keystroke(keyCode, KeyModifiers(ctrl = true, shift = false, alt = true, meta = false))

  private fun plain(keyCode: Int) =
      Keystroke(keyCode, KeyModifiers(ctrl = false, shift = false, alt = false, meta = false))

  private fun editor(stroke: Keystroke, target: String) =
      DefaultShortcut(ShortcutContext.EDITOR, stroke, target)

  private val expectedActions =
      setOf(
          editor(ctrl(KeyEvent.KEYCODE_S), SaveFileAction.ID),
          editor(ctrl(KeyEvent.KEYCODE_F4), CloseFileAction.ID),
          editor(ctrl(KeyEvent.KEYCODE_F), FindInFileAction.ID),
          editor(ctrlShift(KeyEvent.KEYCODE_F), FindInProjectAction.ID),
          editor(ctrlAlt(KeyEvent.KEYCODE_S), PreferencesSidebarAction.ID),
          editor(alt(KeyEvent.KEYCODE_F12), OpenTerminalCommand.ID),
      )

  private val expectedCommandDefaults =
      setOf(
          editor(alt(KeyEvent.KEYCODE_1), ShowSidebarCommand.ID),
          editor(alt(KeyEvent.KEYCODE_4), ShowBottomPanelCommand.ID),
          editor(plain(KeyEvent.KEYCODE_ESCAPE), DismissCommand.ID),
          editor(ctrlShift(KeyEvent.KEYCODE_COMMA), OpenKeymapFileCommand.ID),
          editor(ctrlShift(KeyEvent.KEYCODE_N), FindFilesCommand.ID),
      )

  private fun mainScreen(stroke: Keystroke, target: String) =
      DefaultShortcut(ShortcutContext.MAIN, stroke, target)

  private val expectedMainShortcuts =
      setOf(
          mainScreen(ctrl(KeyEvent.KEYCODE_N), MainCreateProjectCommand.COMMAND_ID),
          mainScreen(ctrl(KeyEvent.KEYCODE_O), MainOpenProjectCommand.COMMAND_ID),
          mainScreen(ctrlShift(KeyEvent.KEYCODE_O), MainCloneRepositoryCommand.COMMAND_ID),
          mainScreen(alt(KeyEvent.KEYCODE_F12), OpenTerminalCommand.ID),
          mainScreen(ctrlAlt(KeyEvent.KEYCODE_S), MainPreferencesCommand.COMMAND_ID),
      )

  private fun defaultBindings(): List<Keybinding> =
      DefaultKeymap.layer().entries.filterIsInstance<KeymapEntry.Add>().map { it.binding }

  private fun defaultBindingOf(target: String): Keybinding =
      defaultBindings().single { it.target == target && ShortcutContext.EDITOR in it.contexts }

  @Test
  fun defaultShortcutsBindTheSameKeysToTheSameActions() {
    val actual =
        defaultBindings()
            .flatMap { binding ->
              binding.contexts.map { shortcutContext ->
                DefaultShortcut(shortcutContext, binding.sequence.strokes.single(), binding.target)
              }
            }
            .toSet()

    assertEquals(expectedActions + expectedCommandDefaults + expectedMainShortcuts, actual)
  }

  /** 要求：Ctrl+Shift+N 在文本输入框里也能打开文件树搜索。 */
  @Test
  fun ctrlShiftNOpensFindFilesFromTextInput() {
    val binding = defaultBindingOf(FindFilesCommand.ID)

    assertTrue(binding.rawArguments.isEmpty())
    assertTrue(binding.firesInTextInput)
  }

  /** 要求：主屏快捷键（Phase 2）在 MAIN 上下文绑定到对应主屏命令。 */
  @Test
  fun mainScreenShortcutsAreBoundInMainContext() {
    val actual =
        defaultBindings().filter { ShortcutContext.MAIN in it.contexts }.map {
          DefaultShortcut(ShortcutContext.MAIN, it.sequence.strokes.single(), it.target)
        }.toSet()

    assertEquals(expectedMainShortcuts, actual)
  }

  /** 要求：原有 action 绑定不带参数，且不在文本输入框有焦点时触发。 */
  @Test
  fun originalShortcutsIgnoreTextInputAndTakeNoArguments() {
    val originals =
        defaultBindings().filter { binding ->
          binding.contexts.any {
            DefaultShortcut(it, binding.sequence.strokes.single(), binding.target) in expectedActions
          }
        }

    assertEquals(expectedActions.size, originals.flatMap { it.contexts }.size)
    originals.forEach { binding ->
      assertFalse(binding.target, binding.firesInTextInput)
      assertTrue(binding.target, binding.rawArguments.isEmpty())
    }
  }

  /** 要求：Alt+1 在文本输入框里也能打开文件树侧栏。 */
  @Test
  fun altOneShowsFileTreeSidebarFromTextInput() {
    val binding = defaultBindingOf(ShowSidebarCommand.ID)

    assertEquals(
        mapOf(ShowSidebarCommand.PARAM_DESTINATION to FileTreeSidebarAction.ID),
        binding.rawArguments,
    )
    assertTrue(binding.firesInTextInput)
  }

  /** 要求：Alt+4 在文本输入框里也能显示构建输出面板。 */
  @Test
  fun altFourShowsBuildOutputFromTextInput() {
    val binding = defaultBindingOf(ShowBottomPanelCommand.ID)

    assertEquals(mapOf(ShowBottomPanelCommand.PARAM_TAB to "buildOutput"), binding.rawArguments)
    assertTrue(binding.firesInTextInput)
  }

  /** 要求：Esc 不带参数，在文本输入框里也能关闭。 */
  @Test
  fun escapeDismissesFromTextInput() {
    val binding = defaultBindingOf(DismissCommand.ID)

    assertTrue(binding.rawArguments.isEmpty())
    assertTrue(binding.firesInTextInput)
  }

  /** 要求：Ctrl+Shift+Comma 不带参数，在文本输入框里也能打开键位文件。 */
  @Test
  fun ctrlShiftCommaOpensKeymapFileFromTextInput() {
    val binding = defaultBindingOf(OpenKeymapFileCommand.ID)

    assertTrue(binding.rawArguments.isEmpty())
    assertTrue(binding.firesInTextInput)
  }

  /** 要求：Alt+F12 打开终端，不带参数，不在文本输入框里触发。 */
  @Test
  fun altF12OpensTerminal() {
    val binding = defaultBindingOf(OpenTerminalCommand.ID)

    assertTrue(binding.rawArguments.isEmpty())
    assertFalse(binding.firesInTextInput)
  }

  /** 要求：默认键位不得抢占 sora-editor 的文本编辑键。 */
  @Test
  fun defaultShortcutsAvoidEditorTextEditingKeys() {
    val editorKeys =
        setOf(
            KeyEvent.KEYCODE_A,
            KeyEvent.KEYCODE_C,
            KeyEvent.KEYCODE_V,
            KeyEvent.KEYCODE_X,
            KeyEvent.KEYCODE_Z,
            KeyEvent.KEYCODE_Y,
            KeyEvent.KEYCODE_SPACE,
        )
    val offending =
        defaultBindings().filter { binding ->
          val stroke = binding.sequence.strokes.single()
          stroke.modifiers.ctrl && stroke.keyCode in editorKeys
        }

    assertTrue(offending.map { it.target }.toString(), offending.isEmpty())
  }
}
