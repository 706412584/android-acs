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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 要求：主屏命令在宿主提供 [MainScreenController] 能力时启用并转发到对应方法；
 * 能力缺失时禁用且不崩溃。
 */
class MainScreenCommandsTest {

  private class FakeMainScreenController : MainScreenController {
    val calls = mutableListOf<String>()

    override fun createProject() {
      calls.add("createProject")
    }

    override fun openProject() {
      calls.add("openProject")
    }

    override fun cloneRepository() {
      calls.add("cloneRepository")
    }

    override fun openTerminal() {
      calls.add("openTerminal")
    }

    override fun openPreferences() {
      calls.add("openPreferences")
    }
  }

  private val controller = FakeMainScreenController()

  private fun contextWith(capabilities: List<Any>): CommandContext =
      CommandContext(ActionData(), capabilities)

  private fun assertDisabledWithoutCapability(command: MainScreenCommand) {
    assertFalse(command.isEnabled(contextWith(emptyList()), CommandArguments.EMPTY))
  }

  @Test
  fun createProjectForwardsToController() {
    val command = MainCreateProjectCommand("Create project")
    assertTrue(command.isEnabled(contextWith(listOf(controller)), CommandArguments.EMPTY))

    command.run(contextWith(listOf(controller)), CommandArguments.EMPTY)

    assertEquals(listOf("createProject"), controller.calls)
  }

  @Test
  fun openProjectForwardsToController() {
    val command = MainOpenProjectCommand("Open project")

    command.run(contextWith(listOf(controller)), CommandArguments.EMPTY)

    assertEquals(listOf("openProject"), controller.calls)
  }

  @Test
  fun cloneRepositoryForwardsToController() {
    val command = MainCloneRepositoryCommand("Clone repository")

    command.run(contextWith(listOf(controller)), CommandArguments.EMPTY)

    assertEquals(listOf("cloneRepository"), controller.calls)
  }

  @Test
  fun preferencesForwardsToController() {
    val command = MainPreferencesCommand("Open preferences")

    command.run(contextWith(listOf(controller)), CommandArguments.EMPTY)

    assertEquals(listOf("openPreferences"), controller.calls)
  }

  @Test
  fun commandsDisabledWithoutController() {
    assertDisabledWithoutCapability(MainCreateProjectCommand("Create project"))
    assertDisabledWithoutCapability(MainOpenProjectCommand("Open project"))
    assertDisabledWithoutCapability(MainCloneRepositoryCommand("Clone repository"))
    assertDisabledWithoutCapability(MainPreferencesCommand("Open preferences"))
  }

  @Test
  fun runWithoutControllerDoesNothing() {
    MainCreateProjectCommand("Create project")
        .run(contextWith(emptyList()), CommandArguments.EMPTY)

    assertTrue(controller.calls.isEmpty())
  }
}
