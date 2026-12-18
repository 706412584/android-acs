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
package com.tom.rv2ide.editor.decoration

import org.appdevforall.codeonthego.plugins.PluginContext
import org.appdevforall.codeonthego.plugins.extensions.DecorationSpan
import org.appdevforall.codeonthego.plugins.extensions.EditorDecorationProvider
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorDecorationRegistryTest {

  private fun provider() =
      object : EditorDecorationProvider {
        override fun initialize(context: PluginContext): Boolean = true

        override fun activate(): Boolean = true

        override fun deactivate(): Boolean = true

        override fun dispose() = Unit

        override fun decorate(
            text: CharSequence,
            start: Int,
            end: Int,
            isDark: Boolean,
        ): List<DecorationSpan> = emptyList()
      }

  @After
  fun tearDown() {
    EditorDecorationRegistry.update(emptyList())
    EditorDecorationRegistry.isDark = false
  }

  @Test
  fun updateReplacesProvidersAndTracksTheme() {
    val first = provider()
    EditorDecorationRegistry.update(listOf(first))
    assertSame(first, EditorDecorationRegistry.providers().single())

    EditorDecorationRegistry.isDark = true
    assertTrue(EditorDecorationRegistry.isDark)

    val second = provider()
    EditorDecorationRegistry.update(listOf(second))
    assertSame(second, EditorDecorationRegistry.providers().single())

    EditorDecorationRegistry.update(emptyList())
    assertTrue(EditorDecorationRegistry.providers().isEmpty())
    EditorDecorationRegistry.isDark = false
    assertFalse(EditorDecorationRegistry.isDark)
  }
}
