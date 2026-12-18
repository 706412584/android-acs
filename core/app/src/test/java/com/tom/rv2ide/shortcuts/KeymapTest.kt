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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeymapTest {

  private fun ctrl(code: Int) =
      Keystroke(code, KeyModifiers(ctrl = true, shift = false, alt = false, meta = false))

  private fun ctrlShift(code: Int) =
      Keystroke(code, KeyModifiers(ctrl = true, shift = true, alt = false, meta = false))

  private fun binding(
      stroke: Keystroke,
      target: String,
      contexts: Set<ShortcutContext>,
      firesInTextInput: Boolean = true,
  ) = Keybinding(KeySequence(listOf(stroke)), target, emptyMap(), contexts, firesInTextInput)

  private fun add(
      stroke: Keystroke,
      target: String,
      contexts: Set<ShortcutContext>,
      firesInTextInput: Boolean = true,
  ) = KeymapEntry.Add(binding(stroke, target, contexts, firesInTextInput))

  private fun remove(
      stroke: Keystroke,
      target: String,
      contexts: Set<ShortcutContext>?,
  ) = KeymapEntry.Remove(KeySequence(listOf(stroke)), target, contexts)

  private fun layer(vararg entries: KeymapEntry) = KeymapLayer("layer", entries.toList())

  private val saveKey = ctrl(KeyEvent.KEYCODE_S)
  private val kKey = ctrl(KeyEvent.KEYCODE_K)
  private val wKey = ctrl(KeyEvent.KEYCODE_W)

  @Test
  fun laterLayerBeatsMoreSpecificContext() {
    val keymap =
        Keymap.compose(
            listOf(
                layer(add(saveKey, "save", setOf(ShortcutContext.EDITOR))),
                layer(add(saveKey, "x", setOf(ShortcutContext.APP_GLOBAL))),
            ),
        )

    val result =
        keymap.candidates(saveKey, setOf(ShortcutContext.APP_GLOBAL, ShortcutContext.EDITOR), false)

    assertEquals(listOf("x", "save"), result.map { it.target })
  }

  @Test
  fun specificityBreaksTiesWithinLayer() {
    val keymap =
        Keymap.compose(
            listOf(
                layer(
                    add(kKey, "g", setOf(ShortcutContext.APP_GLOBAL)),
                    add(kKey, "e", setOf(ShortcutContext.EDITOR)),
                ),
            ),
        )

    val result =
        keymap.candidates(kKey, setOf(ShortcutContext.APP_GLOBAL, ShortcutContext.EDITOR), false)

    assertEquals(listOf("e", "g"), result.map { it.target })
  }

  @Test
  fun laterEntryWinsWithinLayerAndContext() {
    val keymap =
        Keymap.compose(
            listOf(
                layer(
                    add(kKey, "a", setOf(ShortcutContext.EDITOR)),
                    add(kKey, "b", setOf(ShortcutContext.EDITOR)),
                ),
            ),
        )

    val result = keymap.candidates(kKey, setOf(ShortcutContext.EDITOR), false)

    assertEquals(listOf("b", "a"), result.map { it.target })
  }

  @Test
  fun inactiveContextIsExcluded() {
    val keymap = Keymap.compose(listOf(layer(add(kKey, "a", setOf(ShortcutContext.EDITOR)))))

    val result =
        keymap.candidates(kKey, setOf(ShortcutContext.APP_GLOBAL, ShortcutContext.MAIN), false)

    assertTrue(result.isEmpty())
  }

  @Test
  fun modalExcludesEditorBindings() {
    val keymap = Keymap.compose(listOf(layer(add(kKey, "a", setOf(ShortcutContext.EDITOR)))))

    val result =
        keymap.candidates(kKey, setOf(ShortcutContext.APP_GLOBAL, ShortcutContext.MODAL), false)

    assertTrue(result.isEmpty())
  }

  @Test
  fun textInputRule() {
    val keymap =
        Keymap.compose(
            listOf(layer(add(kKey, "a", setOf(ShortcutContext.EDITOR), firesInTextInput = false))),
        )
    val active = setOf(ShortcutContext.EDITOR)

    assertTrue(keymap.candidates(kKey, active, true).isEmpty())
    assertEquals(1, keymap.candidates(kKey, active, false).size)
  }

  @Test
  fun textInputRuleKeepsBindingsThatFireInTextInput() {
    val keymap = Keymap.compose(listOf(layer(add(kKey, "a", setOf(ShortcutContext.EDITOR)))))

    assertEquals(1, keymap.candidates(kKey, setOf(ShortcutContext.EDITOR), true).size)
  }

  @Test
  fun removeWithoutWhenRemovesEveryContext() {
    val keymap =
        Keymap.compose(
            listOf(
                layer(
                    add(wKey, "close", setOf(ShortcutContext.EDITOR)),
                    add(wKey, "close", setOf(ShortcutContext.MAIN)),
                ),
                layer(remove(wKey, "close", null)),
            ),
        )

    assertTrue(keymap.candidates(wKey, setOf(ShortcutContext.EDITOR), false).isEmpty())
    assertTrue(keymap.candidates(wKey, setOf(ShortcutContext.MAIN), false).isEmpty())
  }

  @Test
  fun removeWithWhenOnlyStripsThoseContexts() {
    val keymap =
        Keymap.compose(
            listOf(
                layer(add(wKey, "close", setOf(ShortcutContext.EDITOR, ShortcutContext.MAIN))),
                layer(remove(wKey, "close", setOf(ShortcutContext.MAIN))),
            ),
        )

    assertEquals(1, keymap.candidates(wKey, setOf(ShortcutContext.EDITOR), false).size)
    assertTrue(keymap.candidates(wKey, setOf(ShortcutContext.MAIN), false).isEmpty())
  }

  @Test
  fun removeDoesNotAffectSameOrHigherLayer() {
    val keymap =
        Keymap.compose(
            listOf(
                layer(
                    add(wKey, "close", setOf(ShortcutContext.EDITOR)),
                    remove(wKey, "close", null),
                ),
            ),
        )

    assertEquals(1, keymap.candidates(wKey, setOf(ShortcutContext.EDITOR), false).size)
  }

  @Test
  fun removeDoesNotAffectOtherTargets() {
    val keymap =
        Keymap.compose(
            listOf(
                layer(add(wKey, "close", setOf(ShortcutContext.EDITOR))),
                layer(remove(wKey, "other", null)),
            ),
        )

    assertEquals(1, keymap.candidates(wKey, setOf(ShortcutContext.EDITOR), false).size)
  }

  @Test
  fun differentModifiersDoNotMatch() {
    val keymap = Keymap.compose(listOf(layer(add(kKey, "a", setOf(ShortcutContext.EDITOR)))))

    val result = keymap.candidates(ctrlShift(KeyEvent.KEYCODE_K), setOf(ShortcutContext.EDITOR), false)

    assertTrue(result.isEmpty())
  }

  @Test
  fun multiStrokeSequenceNeverMatchesSingleStroke() {
    val sequence = KeySequence(listOf(kKey, ctrl(KeyEvent.KEYCODE_C)))
    val multi = Keybinding(sequence, "a", emptyMap(), setOf(ShortcutContext.EDITOR), true)
    val keymap = Keymap.compose(listOf(layer(KeymapEntry.Add(multi))))

    assertTrue(keymap.candidates(kKey, setOf(ShortcutContext.EDITOR), false).isEmpty())
  }

  @Test
  fun modifiersFromMetaState() {
    val result = KeyModifiers.fromMetaState(KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)

    assertEquals(KeyModifiers(ctrl = true, shift = true, alt = false, meta = false), result)
  }

  @Test
  fun leftAltIsTheAltModifier() {
    val result = KeyModifiers.fromMetaState(KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON)

    assertEquals(KeyModifiers(ctrl = false, shift = false, alt = true, meta = false), result)
  }

  // 要求：AltGr（右 Alt）用于输入 `{` 等字符，不能算作 Alt 修饰键。
  @Test
  fun rightAltIsNotTheAltModifier() {
    val result = KeyModifiers.fromMetaState(KeyEvent.META_ALT_ON or KeyEvent.META_ALT_RIGHT_ON)

    assertEquals(KeyModifiers.NONE, result)
  }
}
