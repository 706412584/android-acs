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
package com.tom.rv2ide.editor.language

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LspOnlyLanguageRegistryTest {

  @After
  fun tearDown() {
    LspOnlyLanguageRegistry.clear()
  }

  @Test
  fun lookupIsCaseInsensitive() {
    assertTrue(LspOnlyLanguageRegistry.register("MD", "plugin.p.md"))
    assertEquals("plugin.p.md", LspOnlyLanguageRegistry.serverIdFor("md"))
    assertEquals("plugin.p.md", LspOnlyLanguageRegistry.serverIdFor("MD"))
    assertTrue("md" in LspOnlyLanguageRegistry.fileTypes())
  }

  @Test
  fun duplicateRegistrationFailsUntilOwnerUnregisters() {
    assertTrue(LspOnlyLanguageRegistry.register("md", "plugin.a.md"))
    assertFalse(LspOnlyLanguageRegistry.register("md", "plugin.b.md"))
    assertEquals("plugin.a.md", LspOnlyLanguageRegistry.serverIdFor("md"))

    // A different owner cannot unregister; the real owner can.
    assertFalse(LspOnlyLanguageRegistry.unregister("md", "plugin.b.md"))
    assertEquals("plugin.a.md", LspOnlyLanguageRegistry.serverIdFor("md"))
    assertTrue(LspOnlyLanguageRegistry.unregister("MD", "plugin.a.md"))
    assertNull(LspOnlyLanguageRegistry.serverIdFor("md"))
  }

  @Test
  fun blankExtensionAndSecondRegistrationAfterUnregister() {
    assertFalse(LspOnlyLanguageRegistry.register("", "s"))
    assertNull(LspOnlyLanguageRegistry.serverIdFor(""))

    assertTrue(LspOnlyLanguageRegistry.register("md", "plugin.a.md"))
    assertTrue(LspOnlyLanguageRegistry.unregister("md", "plugin.a.md"))
    assertTrue(LspOnlyLanguageRegistry.register("md", "plugin.b.md"))
    assertEquals("plugin.b.md", LspOnlyLanguageRegistry.serverIdFor("md"))
  }
}
