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

import android.content.Context
import com.tom.rv2ide.actions.commands.CommandRegistry
import com.tom.rv2ide.resources.R
import com.tom.rv2ide.shortcuts.KeymapHolder

/**
 * IDE 自己贡献的命令（区别于被包装成命令的 action）。
 *
 * <p>移植自 CoGo 的 `commands/IdeCommands.kt`；ACS 无 Koin，键位存储与协程作用域从
 * [KeymapHolder] 取。
 */
object IdeCommands {

  /**
   * 把全部内置命令注册进 [registry]，标题取自 [context] 的资源。
   *
   * <p>必须在任何 keymap 加载之前调用（`IDEApplication.onCreate`），否则解析器会把
   * `ide.command.*` 内置 ID 误报为未知命令。
   */
  fun registerAll(context: Context, registry: CommandRegistry = CommandRegistry.instance) {
    registry.register(ShowSidebarCommand(context.getString(R.string.command_show_sidebar)))
    registry.register(
        ShowBottomPanelCommand(context.getString(R.string.command_show_bottom_panel)),
    )
    registry.register(DismissCommand(context.getString(R.string.command_dismiss)))
    registry.register(
        OpenKeymapFileCommand(
            context.getString(R.string.command_open_keymap_file),
            KeymapHolder.store::userFile,
            KeymapHolder.applicationScope,
        ),
    )
    registry.register(OpenTerminalCommand(context.getString(R.string.command_open_terminal)))
    // Phase 2：主屏命令（MainActivity 提供 MainScreenController 能力）
    registry.register(MainCreateProjectCommand(context.getString(R.string.command_main_create_project)))
    registry.register(MainOpenProjectCommand(context.getString(R.string.command_main_open_project)))
    registry.register(
        MainCloneRepositoryCommand(context.getString(R.string.command_main_clone_repository)))
    registry.register(MainPreferencesCommand(context.getString(R.string.command_main_preferences)))
    // Phase 3：文件树搜索（编辑器提供 SidebarNavigator + FileSearchController 能力）
    registry.register(FindFilesCommand(context.getString(R.string.command_find_files)))
    // Phase 4：插件动作命令入口（插件菜单/工具栏动作亦可直接以 plugin.<pluginId>.<itemId> 绑定）
    registry.register(RunPluginCommand())
  }
}
