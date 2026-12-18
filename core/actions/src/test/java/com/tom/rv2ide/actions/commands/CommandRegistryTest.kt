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
package com.tom.rv2ide.actions.commands

import android.graphics.drawable.Drawable
import com.tom.rv2ide.actions.ActionData
import com.tom.rv2ide.actions.ActionItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandRegistryTest {

  private class FakeAction(
      override val id: String,
      private val enabledAfterPrepare: Boolean = true,
  ) : ActionItem {
    override var label: String = id
    override var visible: Boolean = true
    override var enabled: Boolean = true
    override var icon: Drawable? = null
    override var requiresUIThread: Boolean = false
    override var location: ActionItem.Location = ActionItem.Location.EDITOR_TOOLBAR

    override fun prepare(data: ActionData) {
      enabled = enabledAfterPrepare
    }

    override suspend fun execAction(data: ActionData): Any = true
  }

  private class FakeCommand(override val id: String) : Command {
    override val title: String = id

    override fun isEnabled(context: CommandContext, arguments: CommandArguments) = true

    override fun run(context: CommandContext, arguments: CommandArguments) = Unit
  }

  private class MapActionLookup : ActionLookup {
    val actions = mutableMapOf<String, ActionItem>()

    override fun find(id: String): ActionItem? = actions[id]
  }

  private class RecordingActionRunner : ActionRunner {
    val runs = mutableListOf<Pair<String, ActionData>>()

    override fun run(action: ActionItem, data: ActionData) {
      runs += action.id to data
    }
  }

  private val lookup = MapActionLookup()
  private val runner = RecordingActionRunner()
  private val registry = CommandRegistry(lookup, runner)

  private fun contextOf(): CommandContext = CommandContext(ActionData(), emptyList())

  @Test
  fun registeredCommandIsFoundBeforeAction() {
    val command = FakeCommand("a")

    assertTrue(registry.register(command))

    assertSame(command, registry.find("a"))
  }

  @Test
  fun unregisteredIdFallsBackToWrappedAction() {
    lookup.actions["x"] = FakeAction("x")
    val context = contextOf()

    val command = registry.find("x")!!
    command.run(context, CommandArguments.EMPTY)

    assertEquals("x", command.id)
    assertEquals(listOf("x" to context.actionData), runner.runs)
  }

  @Test
  fun wrappedActionEnabledReflectsPrepare() {
    lookup.actions["x"] = FakeAction("x", enabledAfterPrepare = false)

    val command = registry.find("x")!!

    assertFalse(command.isEnabled(contextOf(), CommandArguments.EMPTY))
  }

  /** 要求：被包装的 action 是否 enabled 完全取决于 prepare 的结果。 */
  @Test
  fun wrappedActionEnabledWhenPrepareEnables() {
    val action = FakeAction("x", enabledAfterPrepare = true).apply { enabled = false }
    lookup.actions["x"] = action

    val command = registry.find("x")!!

    assertTrue(command.isEnabled(contextOf(), CommandArguments.EMPTY))
  }

  @Test
  fun wrappedActionAcceptsNoArguments() {
    lookup.actions["x"] = FakeAction("x")

    val validation = registry.find("x")!!.argumentSchema.validate(mapOf("k" to "v"))

    assertTrue(validation is CommandArgumentValidation.Invalid)
  }

  @Test
  fun reRegisteringReplaces() {
    val second = FakeCommand("a")
    registry.register(FakeCommand("a"))

    assertTrue(registry.register(second))

    assertSame(second, registry.find("a"))
  }

  @Test
  fun registeringAnActionIdIsRejected() {
    lookup.actions["x"] = FakeAction("x")

    assertFalse(registry.register(FakeCommand("x")))

    assertFalse(registry.find("x") is FakeCommand)
    assertEquals("x", registry.find("x")!!.id)
  }

  @Test
  fun actionRegisteredLaterLosesToCommand() {
    val command = FakeCommand("y")
    registry.register(command)
    lookup.actions["y"] = FakeAction("y")

    assertSame(command, registry.find("y"))
  }

  @Test
  fun unknownIdIsNull() {
    assertNull(registry.find("nope"))
  }
}
