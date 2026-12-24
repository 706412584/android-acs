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
package com.tom.rv2ide.templates.manager

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplateCollectionNamingTest {
  @Test
  fun normalizeStripsExtensionPathAndRejectsReservedOrUnsafeNames() {
    assertEquals("Demo", TemplateCollectionNaming.normalize("Demo"))
    assertEquals("Demo", TemplateCollectionNaming.normalize("Demo.cgt"))
    assertEquals("Demo", TemplateCollectionNaming.normalize("Demo.CGT"))
    assertNull(TemplateCollectionNaming.normalize("a/b/Demo.CGT"))
    assertNull(TemplateCollectionNaming.normalize("a\\b\\Demo.cgt"))
    assertNull(TemplateCollectionNaming.normalize("../x"))
    assertNull(TemplateCollectionNaming.normalize("..cgt"))
    assertNull(TemplateCollectionNaming.normalize(""))
    assertNull(TemplateCollectionNaming.normalize("   "))
    assertNull(TemplateCollectionNaming.normalize("has space"))
    assertNull(TemplateCollectionNaming.normalize(".."))
    assertNull(TemplateCollectionNaming.normalize("."))
    assertNull(TemplateCollectionNaming.normalize("bad\nname"))
    assertNull(TemplateCollectionNaming.normalize("core"))
    assertNull(TemplateCollectionNaming.normalize("CORE.cgt"))
    assertTrue(TemplateCollectionNaming.isValid("Hello-Template_1.0"))
    assertFalse(TemplateCollectionNaming.isValid("core"))
  }

  @Test
  fun suggestUniqueBaseNameSkipsTakenCandidates() =
    runBlocking {
      assertEquals("Demo", TemplateCollectionNaming.suggestUniqueBaseName("Demo") { false })
      assertEquals(
        "Demo-2",
        TemplateCollectionNaming.suggestUniqueBaseName("Demo") { it.lowercase() == "demo" },
      )
      val taken = setOf("Demo", "Demo-2")
      assertEquals(
        "Demo-3",
        TemplateCollectionNaming.suggestUniqueBaseName("Demo") { it in taken },
      )
    }

  @Test
  fun suggestionStaysWithinAttemptBound() =
    runBlocking {
      val suggested =
        TemplateCollectionNaming.suggestUniqueBaseName("Demo", maxAttempts = 3) { true }
      assertEquals("Demo-3", suggested)
      // maxAttempts=1 也不能把已知被占用的原名当建议返回。
      assertEquals(
        "Demo-2",
        TemplateCollectionNaming.suggestUniqueBaseName("Demo", maxAttempts = 1) { true },
      )
    }
}
