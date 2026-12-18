/*
 *  This file is part of AndroidIDE-ACS.
 *
 *  AndroidIDE-ACS is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE-ACS is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidIDE-ACS.  If not, see <https://www.gnu.org/licenses/>.
 */
package com.tom.rv2ide.shortcuts

import android.view.KeyEvent
import com.tom.rv2ide.commands.RunPluginCommand
import com.tom.rv2ide.actions.commands.CommandArgumentValidation
import com.tom.rv2ide.actions.commands.CommandArguments
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginKeymapBridgeTest {

  private fun binding(
      pluginId: String = "my.plugin",
      itemId: String = "run",
      shortcut: String? = "ctrl+shift+p",
      enabled: Boolean = true,
      action: () -> Unit = {},
  ) =
      PluginKeymapBridge.PluginActionBinding(
          pluginId = pluginId,
          itemId = itemId,
          title = "Run",
          shortcut = shortcut,
          isEnabled = enabled,
          enabledProvider = null,
          action = action,
      )

  @Test
  fun parsesShortcutNotations() {
    val expected = KeySequence(
        listOf(
            Keystroke(
                KeyEvent.KEYCODE_P,
                KeyModifiers(ctrl = true, shift = true, alt = false, meta = false),
            ),
        ),
    )
    assertEquals(expected, PluginKeymapBridge.parseShortcut("Ctrl+Shift+P"))
    assertEquals(expected, PluginKeymapBridge.parseShortcut("ctrl+shift+p"))
    assertEquals(expected, PluginKeymapBridge.parseShortcut("Ctrl + Shift + P"))
    assertEquals(expected, PluginKeymapBridge.parseShortcut("  Ctrl Shift P  "))
    assertNull(PluginKeymapBridge.parseShortcut(""))
    assertNull(PluginKeymapBridge.parseShortcut("ctrl+notakey"))
  }

  @Test
  fun buildsOneLayerPerPluginInStableOrder() {
    val layers =
        PluginKeymapBridge.buildLayers(
            listOf(
                binding(pluginId = "z.plugin", itemId = "a", shortcut = "ctrl+alt+a"),
                binding(pluginId = "a.plugin", itemId = "b", shortcut = null),
                binding(pluginId = "a.plugin", itemId = "c", shortcut = "ctrl+alt+c"),
            ),
        )

    assertEquals(listOf("plugin:a.plugin", "plugin:z.plugin"), layers.map { it.name })
    val entry = layers.first().entries.single() as KeymapEntry.Add
    assertEquals("plugin.a.plugin.c", entry.binding.target)
    assertEquals(setOf(ShortcutContext.EDITOR), entry.binding.contexts)
    assertFalse(entry.binding.firesInTextInput)
  }

  @Test
  fun pluginLayerSitsBetweenDefaultsAndUserLayer() {
    val pluginStroke =
        Keystroke(
            KeyEvent.KEYCODE_P,
            KeyModifiers(ctrl = true, shift = false, alt = true, meta = false),
        )
    val contexts = setOf(ShortcutContext.EDITOR)
    val defaults =
        KeymapLayer(
            "defaults",
            listOf(
                KeymapEntry.Add(
                    Keybinding(KeySequence(listOf(pluginStroke)), "default.action", emptyMap(), contexts, false),
                ),
            ),
        )
    val store =
        KeymapStore(
            userFileProvider = { null },
            defaults = defaults,
            parser = KeymapFileParser { null },
            pluginLayers = {
              PluginKeymapBridge.buildLayers(
                  listOf(binding(shortcut = "ctrl+alt+p", action = {}))
              )
            },
        )

    store.reloadPluginLayers()
    assertEquals(
        listOf("plugin.my.plugin.run", "default.action"),
        store.keymap.candidates(pluginStroke, contexts, false).map { it.target },
    )
  }

  @Test
  fun userLayerCanUnbindPluginBinding() {
    val userFile = java.io.File.createTempFile("keymap-plugin", ".json")
    try {
      userFile.writeText(
          """{"version":1,"bindings":[{"key":"ctrl+shift+p","command":"-plugin.my.plugin.run"}]}"""
      )
      val store =
          KeymapStore(
              userFileProvider = { userFile },
              defaults = KeymapLayer("defaults", emptyList()),
              parser = KeymapFileParser { null },
              pluginLayers = {
                PluginKeymapBridge.buildLayers(listOf(binding(shortcut = "ctrl+shift+p")))
              },
          )
      store.reloadIfChanged()
      val stroke =
          Keystroke(
              KeyEvent.KEYCODE_P,
              KeyModifiers(ctrl = true, shift = true, alt = false, meta = false),
          )
      assertTrue(store.keymap.candidates(stroke, setOf(ShortcutContext.EDITOR), false).isEmpty())
    } finally {
      userFile.delete()
    }
  }

  @Test
  fun bindingInvokesActionAndIsolatesFailures() {
    var ran = 0
    val ok = binding(action = { ran++ })
    assertTrue(ok.isCurrentlyEnabled())
    ok.invoke()
    assertEquals(1, ran)

    val broken = binding(action = { throw IllegalStateException("boom") })
    broken.invoke()
    val disabled =
        binding(enabled = true).copy(enabledProvider = { throw IllegalStateException("no") })
    assertFalse(disabled.isCurrentlyEnabled())
  }

  @Test
  fun runPluginCommandValidatesArguments() {
    val command = RunPluginCommand()
    val schema = command.argumentSchema
    assertTrue(schema.validate(mapOf("plugin" to "my.plugin", "item" to "run")) is CommandArgumentValidation.Valid)
    assertTrue(schema.validate(mapOf("plugin" to "my.plugin")) is CommandArgumentValidation.Invalid)
    assertNotNull(CommandArguments.EMPTY)
  }
}
