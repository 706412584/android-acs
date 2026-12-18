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

import com.tom.rv2ide.actions.ActionData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class CommandContextTest {

  private interface FakeCapability

  private interface UnrelatedCapability

  private class FirstFake : FakeCapability

  private class SecondFake : FakeCapability

  private fun contextOf(vararg capabilities: Any): CommandContext =
      CommandContext(ActionData(), capabilities.toList())

  @Test
  fun contextFindsCapabilityByInterface() {
    val fake = FirstFake()
    val context = contextOf(fake)

    assertSame(fake, context.capability<FakeCapability>())
    assertNull(context.capability<UnrelatedCapability>())
  }

  @Test
  fun capabilitiesKeepListOrder() {
    val first = FirstFake()
    val second = SecondFake()
    val context = contextOf(first, second)

    assertEquals(listOf<FakeCapability>(first, second), context.capabilities<FakeCapability>())
  }
}
