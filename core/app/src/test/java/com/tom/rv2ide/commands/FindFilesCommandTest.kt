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
package com.tom.rv2ide.commands

import com.tom.rv2ide.actions.ActionData
import com.tom.rv2ide.actions.commands.CommandArguments
import com.tom.rv2ide.actions.commands.CommandContext
import com.tom.rv2ide.actions.sidebar.FileTreeSidebarAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 要求：FindFilesCommand 打开文件树侧栏并打开搜索；缺少任一能力时禁用。
 */
class FindFilesCommandTest {

  private class FakeSidebarNavigator : SidebarNavigator {
    var openOn: String? = null

    override fun hasDestination(destination: String): Boolean = true

    override fun isOpenOn(destination: String): Boolean = openOn == destination

    override fun open(destination: String) {
      openOn = destination
    }

    override fun close() {
      openOn = null
    }
  }

  private class FakeFileSearchController : FileSearchController {
    override var isSearchOpen: Boolean = false

    override fun openSearch() {
      isSearchOpen = true
    }

    override fun closeSearch() {
      isSearchOpen = false
    }
  }

  private val command = FindFilesCommand(title = "Find files")
  private val navigator = FakeSidebarNavigator()
  private val search = FakeFileSearchController()

  private fun contextWith(capabilities: List<Any>): CommandContext =
      CommandContext(ActionData(), capabilities)

  @Test
  fun opensFileTreeSidebarAndSearch() {
    command.run(contextWith(listOf(navigator, search)), CommandArguments.EMPTY)

    assertEquals(FileTreeSidebarAction.ID, navigator.openOn)
    assertTrue(search.isSearchOpen)
  }

  @Test
  fun disabledWithoutNavigator() {
    assertFalse(command.isEnabled(contextWith(listOf(search)), CommandArguments.EMPTY))
  }

  @Test
  fun disabledWithoutFileSearch() {
    assertFalse(command.isEnabled(contextWith(listOf(navigator)), CommandArguments.EMPTY))
  }

  @Test
  fun enabledWithBothCapabilities() {
    assertTrue(command.isEnabled(contextWith(listOf(navigator, search)), CommandArguments.EMPTY))
  }
}
