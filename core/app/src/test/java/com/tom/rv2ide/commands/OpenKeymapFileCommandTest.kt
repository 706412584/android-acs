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

import com.tom.rv2ide.actions.ActionData
import com.tom.rv2ide.actions.commands.CommandArguments
import com.tom.rv2ide.actions.commands.CommandContext
import com.tom.rv2ide.shortcuts.KeymapFileParser
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 要求：打开键位文件时，文件缺失则创建为空的合法 keymap；已有内容永不覆盖；创建后打开它。
 */
class OpenKeymapFileCommandTest {

  @Rule @JvmField val temporaryFolder = TemporaryFolder()

  private class RecordingEditorFileOpener : EditorFileOpener {
    val opened = mutableListOf<File>()

    override fun open(file: File) {
      opened += file
    }
  }

  private val job = SupervisorJob()
  private val opener = RecordingEditorFileOpener()

  private fun keymapFile(): File = File(temporaryFolder.root, "home/keybindings.json")

  private fun commandFor(file: File?): OpenKeymapFileCommand =
      OpenKeymapFileCommand(
          title = "Open keymap file",
          keymapFile = { file },
          scope = CoroutineScope(job + Dispatchers.Unconfined),
          ioDispatcher = Dispatchers.Unconfined,
          mainDispatcher = Dispatchers.Unconfined,
      )

  private fun contextWith(capabilities: List<Any>): CommandContext =
      CommandContext(ActionData(), capabilities)

  private fun runToCompletion(command: OpenKeymapFileCommand) {
    command.run(contextWith(listOf(opener)), CommandArguments.EMPTY)
    runBlocking { job.children.toList().joinAll() }
  }

  @Test
  fun openKeymapFileCreatesMissingFileWithEmptyBindings() {
    val file = keymapFile()

    runToCompletion(commandFor(file))

    val result = KeymapFileParser { null }.parse(file.readText(), "user")
    assertTrue(result.problems.isEmpty())
    assertTrue(result.layer.entries.isEmpty())
  }

  @Test
  fun openKeymapFileKeepsExistingContent() {
    val file = keymapFile()
    file.parentFile!!.mkdirs()
    val existing = """{"version": 1, "bindings": [{"key": "ctrl+k", "command": "x"}]}"""
    file.writeText(existing)

    runToCompletion(commandFor(file))

    assertEquals(existing, file.readText())
  }

  @Test
  fun openKeymapFileOpensIt() {
    val file = keymapFile()

    runToCompletion(commandFor(file))

    assertEquals(listOf(file), opener.opened)
  }

  @Test
  fun openKeymapFileDisabledWithoutOpener() {
    assertFalse(commandFor(keymapFile()).isEnabled(contextWith(emptyList()), CommandArguments.EMPTY))
  }

  @Test
  fun openKeymapFileDisabledUntilFileLocationKnown() {
    assertFalse(commandFor(null).isEnabled(contextWith(listOf(opener)), CommandArguments.EMPTY))
  }

  @Test
  fun openKeymapFileEnabledWithOpenerAndFile() {
    assertTrue(
        commandFor(keymapFile()).isEnabled(contextWith(listOf(opener)), CommandArguments.EMPTY),
    )
  }
}
