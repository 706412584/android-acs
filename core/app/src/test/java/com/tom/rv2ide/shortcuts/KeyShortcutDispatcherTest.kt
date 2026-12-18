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
import com.tom.rv2ide.actions.ActionData
import com.tom.rv2ide.actions.commands.Command
import com.tom.rv2ide.actions.commands.CommandArgumentSchema
import com.tom.rv2ide.actions.commands.CommandArguments
import com.tom.rv2ide.actions.commands.CommandContext
import com.tom.rv2ide.actions.commands.CommandParameter
import com.tom.rv2ide.actions.commands.CommandParameterType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 要求：一次按键执行激活上下文中绑定到它的排序最靠前的可用命令，否则把按键透传。
 *
 * <p>纯 JVM 测试使用 `dispatch(Keystroke, …)` 重载；`KeyEvent` 的构造/分发需要 Robolectric，
 * 这里不引入。
 */
class KeyShortcutDispatcherTest {

  private class RecordingCommand(
      override val id: String,
      override val argumentSchema: CommandArgumentSchema = CommandArgumentSchema.NONE,
  ) : Command {
    var enabled = true
    var runs = 0

    override val title: String
      get() = id

    override fun isEnabled(context: CommandContext, arguments: CommandArguments): Boolean = enabled

    override fun run(context: CommandContext, arguments: CommandArguments) {
      runs++
    }
  }

  private val saveKey =
      Keystroke(KeyEvent.KEYCODE_S, KeyModifiers(ctrl = true, shift = false, alt = false, meta = false))
  private val kKey =
      Keystroke(KeyEvent.KEYCODE_K, KeyModifiers(ctrl = true, shift = false, alt = false, meta = false))

  private val editorScreen =
      KeyDispatchRequest(ShortcutContext.EDITOR, hasModal = false, focusIsTextInput = false)

  private var contextBuilds = 0

  private val commandContext: () -> CommandContext = {
    contextBuilds++
    CommandContext(ActionData(), emptyList())
  }

  private fun binding(
      stroke: Keystroke,
      target: String,
      contexts: Set<ShortcutContext>,
  ) = Keybinding(KeySequence(listOf(stroke)), target, emptyMap(), contexts, firesInTextInput = false)

  private fun layer(vararg bindings: Keybinding) = KeymapLayer("test", bindings.map { KeymapEntry.Add(it) })

  private fun dispatcher(
      layers: List<KeymapLayer>,
      commands: List<Command>,
  ): KeyShortcutDispatcher {
    val keymap = Keymap.compose(layers)
    val byId = commands.associateBy { it.id }
    return KeyShortcutDispatcher({ keymap }, byId::get)
  }

  @Test
  fun runsFirstEnabledCandidate() {
    val save = RecordingCommand("save")
    val dispatcher =
        dispatcher(listOf(layer(binding(saveKey, "save", setOf(ShortcutContext.EDITOR)))), listOf(save))

    val consumed = dispatcher.dispatch(saveKey, editorScreen, commandContext)

    assertTrue(consumed)
    assertEquals(1, save.runs)
  }

  @Test
  fun fallsThroughPastDisabled() {
    val lower = RecordingCommand("lower")
    val higher = RecordingCommand("higher").apply { enabled = false }
    val dispatcher =
        dispatcher(
            listOf(
                layer(binding(saveKey, "lower", setOf(ShortcutContext.EDITOR))),
                layer(binding(saveKey, "higher", setOf(ShortcutContext.EDITOR))),
            ),
            listOf(lower, higher),
        )

    val consumed = dispatcher.dispatch(saveKey, editorScreen, commandContext)

    assertTrue(consumed)
    assertEquals(0, higher.runs)
    assertEquals(1, lower.runs)
  }

  @Test
  fun nothingEnabledPassesKeyThrough() {
    val save = RecordingCommand("save").apply { enabled = false }
    val dispatcher =
        dispatcher(listOf(layer(binding(saveKey, "save", setOf(ShortcutContext.EDITOR)))), listOf(save))

    val consumed = dispatcher.dispatch(saveKey, editorScreen, commandContext)

    assertFalse(consumed)
    assertEquals(0, save.runs)
  }

  @Test
  fun modalBlocksEditorCommand() {
    val save = RecordingCommand("save")
    val dispatcher =
        dispatcher(listOf(layer(binding(saveKey, "save", setOf(ShortcutContext.EDITOR)))), listOf(save))
    val modalOverEditor = editorScreen.copy(hasModal = true)

    val consumed = dispatcher.dispatch(saveKey, modalOverEditor, commandContext)

    assertFalse(consumed)
    assertEquals(0, save.runs)
  }

  @Test
  fun textInputBlocksUnlessOptedIn() {
    val save = RecordingCommand("save")
    val optedIn = RecordingCommand("optedIn")
    val dispatcher =
        dispatcher(
            listOf(
                layer(
                    binding(saveKey, "save", setOf(ShortcutContext.EDITOR)),
                    binding(kKey, "optedIn", setOf(ShortcutContext.EDITOR))
                        .copy(firesInTextInput = true),
                ),
            ),
            listOf(save, optedIn),
        )
    val typing = editorScreen.copy(focusIsTextInput = true)

    val saveConsumed = dispatcher.dispatch(saveKey, typing, commandContext)
    val optedInConsumed = dispatcher.dispatch(kKey, typing, commandContext)

    assertFalse(saveConsumed)
    assertEquals(0, save.runs)
    assertTrue(optedInConsumed)
    assertEquals(1, optedIn.runs)
  }

  @Test
  fun invalidArgumentsSkipCandidate() {
    val numberSchema =
        CommandArgumentSchema(
            listOf(CommandParameter("count", CommandParameterType.WholeNumber, isRequired = true)),
        )
    val needsNumber = RecordingCommand("needsNumber", numberSchema)
    val fallback = RecordingCommand("fallback")
    val badArguments =
        binding(saveKey, "needsNumber", setOf(ShortcutContext.EDITOR))
            .copy(rawArguments = mapOf("count" to "many"))
    val dispatcher =
        dispatcher(
            listOf(
                layer(binding(saveKey, "fallback", setOf(ShortcutContext.EDITOR))),
                layer(badArguments),
            ),
            listOf(needsNumber, fallback),
        )

    val consumed = dispatcher.dispatch(saveKey, editorScreen, commandContext)

    assertTrue(consumed)
    assertEquals(0, needsNumber.runs)
    assertEquals(1, fallback.runs)
  }

  @Test
  fun unresolvedTargetIsSkipped() {
    val fallback = RecordingCommand("fallback")
    val dispatcher =
        dispatcher(
            listOf(
                layer(binding(saveKey, "fallback", setOf(ShortcutContext.EDITOR))),
                layer(binding(saveKey, "missing", setOf(ShortcutContext.EDITOR))),
            ),
            listOf(fallback),
        )

    val consumed = dispatcher.dispatch(saveKey, editorScreen, commandContext)

    assertTrue(consumed)
    assertEquals(1, fallback.runs)
  }

  @Test
  fun contextBuiltAtMostOnce() {
    val lower = RecordingCommand("lower")
    val higher = RecordingCommand("higher").apply { enabled = false }
    val dispatcher =
        dispatcher(
            listOf(
                layer(binding(saveKey, "lower", setOf(ShortcutContext.EDITOR))),
                layer(binding(saveKey, "higher", setOf(ShortcutContext.EDITOR))),
            ),
            listOf(lower, higher),
        )

    dispatcher.dispatch(saveKey, editorScreen, commandContext)

    assertEquals(1, contextBuilds)
  }
}
