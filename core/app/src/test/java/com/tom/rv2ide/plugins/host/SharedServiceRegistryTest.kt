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

import org.appdevforall.codeonthego.plugins.manager.context.SharedServiceRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedServiceRegistryTest {

  private interface DemoService

  private class DemoImpl(val name: String) : DemoService

  @Test
  fun removeAllDropsOnlyTheGivenProvider() {
    val registry = SharedServiceRegistry()
    val a = DemoImpl("a")
    val b = DemoImpl("b")
    registry.register("plugin.a", DemoService::class.java, a)
    registry.register("plugin.b", DemoService::class.java, b)

    assertEquals(a, registry.get("plugin.a", DemoService::class.java))
    assertEquals(b, registry.get("plugin.b", DemoService::class.java))

    registry.removeAll("plugin.a")
    assertNull(registry.get("plugin.a", DemoService::class.java))
    assertTrue(registry.providedBy("plugin.a").isEmpty())
    // Other providers are untouched.
    assertEquals(b, registry.get("plugin.b", DemoService::class.java))
  }
}
