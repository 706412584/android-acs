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
package com.tom.rv2ide.plugins.host

import com.tom.rv2ide.lsp.common.ProcessLanguageServer
import com.tom.rv2ide.utils.Environment
import java.io.File
import java.nio.file.Path
import org.appdevforall.codeonthego.plugins.extensions.LanguageServerDefinition

/**
 * 01 P2：插件 `LanguageExtension` 声明的外部语言服务器（stdio JSON-RPC）。
 *
 * <p>复用宿主已有的 [ProcessLanguageServer] 实现（懒启动、initialize 握手、文档同步、
 * 诊断推送、崩溃后按需重启），只提供插件差异点：命令、环境变量、initializationOptions
 * 与 languageId。命令首项不带路径时按 Termux `$PREFIX/bin/<cmd>` 解析（与 CoGo 一致）。
 *
 * <p>权限门禁在 `PluginManager.isLanguageAllowed`：声明 server 需要 `system.commands`，
 * 空命令/非法环境变量在注册前已被拒绝。
 */
class PluginExternalLanguageServer(
    override val serverId: String,
    private val languageId: String,
    override val fileExtensions: Set<String>,
    private val definition: LanguageServerDefinition,
) : ProcessLanguageServer() {

  override val unavailableMessage: String
    get() {
      val executable = definition.command.firstOrNull().orEmpty()
      return "Plugin language server for '$languageId' is not available (cannot start '$executable')"
    }

  override fun languageIdFor(file: Path): String = languageId

  override fun createCommand(fallbackFile: Path?): List<String>? {
    if (definition.command.isEmpty()) return null
    val command = definition.command.toMutableList()
    val executable = command[0]
    if ('/' !in executable && '\\' !in executable) {
      val termuxExecutable = Environment.PREFIX?.let { File(File(it, "bin"), executable) }
      if (termuxExecutable != null && termuxExecutable.canExecute()) {
        command[0] = termuxExecutable.absolutePath
      }
    }
    return command
  }

  override fun extraEnvironment(): Map<String, String> = definition.environment

  override fun initializationOptions(): Map<String, Any?> = definition.initializationOptions
}
