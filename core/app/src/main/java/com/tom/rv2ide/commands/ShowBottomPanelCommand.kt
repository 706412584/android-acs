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
import com.tom.rv2ide.actions.commands.CommandArgumentSchema
import com.tom.rv2ide.actions.commands.CommandArguments
import com.tom.rv2ide.actions.commands.CommandContext
import com.tom.rv2ide.actions.commands.CommandParameter
import com.tom.rv2ide.actions.commands.CommandParameterType
import com.tom.rv2ide.actions.commands.capability
import com.tom.rv2ide.adapters.EditorBottomSheetTabAdapter

/**
 * 切换编辑器底部面板到某个 tab：在该 tab 展开，若已在该 tab 展开则收起。
 *
 * <p>移植自 CoGo 的 `commands/ShowBottomPanelCommand.kt`；[TABS] 使用 ACS 的 6 个 tab 词汇。
 *
 * @property title 人类可读名称。
 */
class ShowBottomPanelCommand(override val title: String) : Command {

  override val id: String
    get() = ID

  override val argumentSchema: CommandArgumentSchema
    get() = SCHEMA

  override fun isEnabled(context: CommandContext, arguments: CommandArguments): Boolean =
      context.capability<BottomPanelController>() != null

  override fun run(context: CommandContext, arguments: CommandArguments) {
    val tab = arguments.text(PARAM_TAB)?.let(TABS::get) ?: return
    val controller = context.capability<BottomPanelController>() ?: return
    if (controller.isExpandedOn(tab)) {
      controller.collapse()
    } else {
      controller.expand(tab)
    }
  }

  companion object {
    /** 键位绑定引用的 ID。 */
    const val ID = "ide.command.bottomPanel.show"

    /** 指定要显示的 tab 的参数名，例如 `buildOutput`。 */
    const val PARAM_TAB = "tab"

    // 名字是 keymap 文件里的词汇；常量是 tab 位置，可能移动。
    private val TABS =
        mapOf(
            "buildOutput" to EditorBottomSheetTabAdapter.TAB_BUILD_OUTPUT,
            "appLogs" to EditorBottomSheetTabAdapter.TAB_APPLICATION_LOGS,
            "terminal" to EditorBottomSheetTabAdapter.TAB_TERMINAL,
            "ideLogs" to EditorBottomSheetTabAdapter.TAB_IDE_LOGS,
            "diagnostics" to EditorBottomSheetTabAdapter.TAB_DIAGNOSTICS,
            "searchResults" to EditorBottomSheetTabAdapter.TAB_SEARCH_RESULTS,
        )

    private val SCHEMA =
        CommandArgumentSchema(
            listOf(
                CommandParameter(
                    PARAM_TAB,
                    CommandParameterType.OneOf(TABS.keys),
                    isRequired = true,
                ),
            ),
        )
  }
}
