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

import com.tom.rv2ide.actions.commands.Command
import com.tom.rv2ide.actions.commands.CommandArguments
import com.tom.rv2ide.actions.commands.CommandContext
import com.tom.rv2ide.actions.commands.capability
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

/**
 * 在编辑器中打开用户键位文件；文件不存在时先创建一份空键位文件。
 *
 * <p>移植自 CoGo 的 `commands/OpenKeymapFileCommand.kt`。
 *
 * @property title 人类可读名称。
 * @param keymapFile 提供键位文件；位置尚未确定时返回 null。
 * @param scope 执行文件创建的协程作用域，必须比触发命令的界面活得更久。
 * @param ioDispatcher 文件 I/O 调度器（单测可注入）。
 * @param mainDispatcher 打开文件的调度器（单测可注入）。
 */
class OpenKeymapFileCommand(
    override val title: String,
    private val keymapFile: () -> File?,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
) : Command {

  override val id: String
    get() = ID

  override fun isEnabled(context: CommandContext, arguments: CommandArguments): Boolean =
      keymapFile() != null && context.capability<EditorFileOpener>() != null

  override fun run(context: CommandContext, arguments: CommandArguments) {
    val file = keymapFile() ?: return
    val opener = context.capability<EditorFileOpener>() ?: return
    scope.launch {
      val exists = withContext(ioDispatcher) { createIfMissing(file) }
      if (exists) {
        withContext(mainDispatcher) { opener.open(file) }
      }
    }
  }

  private fun createIfMissing(file: File): Boolean =
      try {
        file.parentFile?.mkdirs()
        // CREATE_NEW 让存在性检查与创建成为一步，中途保存的文件不会被覆盖。
        Files.write(
            file.toPath(),
            EMPTY_KEYMAP.toByteArray(),
            StandardOpenOption.CREATE_NEW,
            StandardOpenOption.WRITE,
        )
        true
      } catch (e: FileAlreadyExistsException) {
        true
      } catch (e: IOException) {
        log.error("Cannot create keymap file {}", file, e)
        false
      }

  companion object {
    /** 键位绑定引用的 ID。 */
    const val ID = "ide.command.keymap.openFile"

    private const val EMPTY_KEYMAP = """{"version": 1, "bindings": []}"""

    private val log = LoggerFactory.getLogger(OpenKeymapFileCommand::class.java)
  }
}
