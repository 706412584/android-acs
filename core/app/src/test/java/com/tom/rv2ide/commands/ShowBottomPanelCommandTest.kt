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
import com.tom.rv2ide.actions.commands.CommandArgumentValidation
import com.tom.rv2ide.actions.commands.CommandArguments
import com.tom.rv2ide.actions.commands.CommandContext
import com.tom.rv2ide.adapters.EditorBottomSheetTabAdapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 要求：show-bottom-panel 命令在指定 tab 展开编辑器底部面板；已经展开在该 tab 时收起。
 */
class ShowBottomPanelCommandTest {

  private class FakeBottomPanelController : BottomPanelController {
    var expandedOn: Int? = null

    override fun isExpandedOn(tab: Int): Boolean = expandedOn == tab

    override fun expand(tab: Int) {
      expandedOn = tab
    }

    override fun collapse() {
      expandedOn = null
    }
  }

  private val command = ShowBottomPanelCommand(title = "Show bottom panel")
  private val controller = FakeBottomPanelController()

  private fun contextWith(capabilities: List<Any>): CommandContext =
      CommandContext(ActionData(), capabilities)

  private fun argumentsFor(tab: String): CommandArguments {
    val validation = command.argumentSchema.validate(mapOf(ShowBottomPanelCommand.PARAM_TAB to tab))
    return (validation as CommandArgumentValidation.Valid).arguments
  }

  @Test
  fun expandsBuildOutput() {
    command.run(contextWith(listOf(controller)), argumentsFor("buildOutput"))

    assertEquals(EditorBottomSheetTabAdapter.TAB_BUILD_OUTPUT, controller.expandedOn)
  }

  @Test
  fun collapsesWhenExpandedOnSameTab() {
    controller.expandedOn = EditorBottomSheetTabAdapter.TAB_BUILD_OUTPUT

    command.run(contextWith(listOf(controller)), argumentsFor("buildOutput"))

    assertNull(controller.expandedOn)
  }

  @Test
  fun switchesTabWhenExpandedOnOtherTab() {
    controller.expandedOn = EditorBottomSheetTabAdapter.TAB_IDE_LOGS

    command.run(contextWith(listOf(controller)), argumentsFor("buildOutput"))

    assertEquals(EditorBottomSheetTabAdapter.TAB_BUILD_OUTPUT, controller.expandedOn)
  }

  @Test
  fun everyTabNameMapsToItsConstant() {
    val expected =
        mapOf(
            "buildOutput" to EditorBottomSheetTabAdapter.TAB_BUILD_OUTPUT,
            "appLogs" to EditorBottomSheetTabAdapter.TAB_APPLICATION_LOGS,
            "terminal" to EditorBottomSheetTabAdapter.TAB_TERMINAL,
            "ideLogs" to EditorBottomSheetTabAdapter.TAB_IDE_LOGS,
            "diagnostics" to EditorBottomSheetTabAdapter.TAB_DIAGNOSTICS,
            "searchResults" to EditorBottomSheetTabAdapter.TAB_SEARCH_RESULTS,
        )

    val actual =
        expected.keys.associateWith { name ->
          val fresh = FakeBottomPanelController()
          command.run(contextWith(listOf(fresh)), argumentsFor(name))
          fresh.expandedOn
        }

    assertEquals(expected, actual)
  }

  @Test
  fun rejectsUnknownTabName() {
    assertTrue(
        command.argumentSchema.validate(mapOf(ShowBottomPanelCommand.PARAM_TAB to "debugger"))
            is CommandArgumentValidation.Invalid,
    )
  }

  @Test
  fun disabledWithoutController() {
    assertFalse(command.isEnabled(contextWith(emptyList()), argumentsFor("buildOutput")))
  }

  @Test
  fun enabledWithController() {
    assertTrue(command.isEnabled(contextWith(listOf(controller)), argumentsFor("buildOutput")))
  }
}
