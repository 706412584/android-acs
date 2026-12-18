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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 要求：show-sidebar 命令在请求的目的地打开编辑器侧栏；已经打开在该目的地时关闭。
 */
class ShowSidebarCommandTest {

  private class FakeSidebarNavigator(private val destinations: Set<String>) : SidebarNavigator {
    var openOn: String? = null

    override fun hasDestination(destination: String): Boolean = destination in destinations

    override fun isOpenOn(destination: String): Boolean = openOn == destination

    override fun open(destination: String) {
      openOn = destination
    }

    override fun close() {
      openOn = null
    }
  }

  private val command = ShowSidebarCommand(title = "Show sidebar")
  private val navigator = FakeSidebarNavigator(setOf(FILE_TREE, OUTLINE))

  private fun contextWith(capabilities: List<Any>): CommandContext =
      CommandContext(ActionData(), capabilities)

  private fun argumentsFor(destination: String): CommandArguments {
    val validation =
        command.argumentSchema.validate(mapOf(ShowSidebarCommand.PARAM_DESTINATION to destination))
    return (validation as CommandArgumentValidation.Valid).arguments
  }

  @Test
  fun opensWhenClosed() {
    command.run(contextWith(listOf(navigator)), argumentsFor(FILE_TREE))

    assertEquals(FILE_TREE, navigator.openOn)
  }

  @Test
  fun closesWhenOpenOnSameDestination() {
    navigator.openOn = FILE_TREE

    command.run(contextWith(listOf(navigator)), argumentsFor(FILE_TREE))

    assertNull(navigator.openOn)
  }

  @Test
  fun opensWhenOpenOnOtherDestination() {
    navigator.openOn = OUTLINE

    command.run(contextWith(listOf(navigator)), argumentsFor(FILE_TREE))

    assertEquals(FILE_TREE, navigator.openOn)
  }

  @Test
  fun disabledWithoutNavigator() {
    assertFalse(command.isEnabled(contextWith(emptyList()), argumentsFor(FILE_TREE)))
  }

  @Test
  fun disabledForUnknownDestination() {
    assertFalse(command.isEnabled(contextWith(listOf(navigator)), argumentsFor("unknown")))
  }

  @Test
  fun enabledForKnownDestination() {
    assertTrue(command.isEnabled(contextWith(listOf(navigator)), argumentsFor(FILE_TREE)))
  }

  @Test
  fun requiresDestinationArgument() {
    assertTrue(command.argumentSchema.validate(emptyMap()) is CommandArgumentValidation.Invalid)
  }

  private companion object {
    const val FILE_TREE = "fileTree"
    const val OUTLINE = "outline"
  }
}
