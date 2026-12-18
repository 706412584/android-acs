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

import com.tom.rv2ide.lsp.snippets.SnippetRegistry
import org.appdevforall.codeonthego.plugins.PluginContext
import org.appdevforall.codeonthego.plugins.extensions.SnippetContribution
import org.appdevforall.codeonthego.plugins.extensions.SnippetExtension
import org.appdevforall.codeonthego.plugins.manager.snippets.PluginSnippetManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginSnippetBridgeTest {

  private class FakeSnippetPlugin(
      private val contributions: List<SnippetContribution>,
  ) : SnippetExtension {
    override fun initialize(context: PluginContext): Boolean = true

    override fun activate(): Boolean = true

    override fun deactivate(): Boolean = true

    override fun dispose() {}

    override fun getSnippetContributions(): List<SnippetContribution> = contributions
  }

  @After
  fun cleanUp() {
    SnippetRegistry.clear()
    PluginSnippetManager.getInstance().cleanupPlugin("bridge.test")
  }

  @Test
  fun registersNormalizesAndUnregistersPluginSnippets() {
    val manager = PluginSnippetManager.getInstance()
    manager.registerPlugin(
        "bridge.test",
        FakeSnippetPlugin(
            listOf(
                SnippetContribution("java", "GLOBAL", "psvm", "main method", listOf("public static void main(String[] args) {", "\t$0", "}")),
                SnippetContribution("xml", "layout_tag", "cardview", "CardView", listOf("<androidx.cardview.widget.CardView />")),
                SnippetContribution("kt", "top_level", "funmain", "main", listOf("fun main() {", "\t", "}")),
            )))

    PluginSnippetBridge.syncAll()

    val java = SnippetRegistry.pluginSnippets("java", "global")
    assertEquals(1, java.size)
    assertEquals("psvm", java[0].prefix)
    assertEquals("main method", java[0].description)
    assertEquals(3, java[0].body.size)

    val xml = SnippetRegistry.pluginSnippets("xml", "layout-tag")
    assertEquals("cardview", xml.single().prefix)

    // Language alias `kt` is normalized to `kotlin`; scope `top_level` to `top-level`.
    assertEquals("funmain", SnippetRegistry.pluginSnippets("kotlin", "top-level").single().prefix)

    // Refresh reads the latest contributions from the plugin.
    val updated = FakeSnippetPlugin(listOf(SnippetContribution("java", "member", "getter", "getter", listOf("get() = $0"))))
    manager.registerPlugin("bridge.test", updated)
    PluginSnippetBridge.refreshPlugin("bridge.test")
    assertTrue(SnippetRegistry.pluginSnippets("java", "global").isEmpty())
    assertEquals("getter", SnippetRegistry.pluginSnippets("java", "member").single().prefix)

    // Cleanup (disable/unload) removes the plugin's snippets.
    manager.cleanupPlugin("bridge.test")
    PluginSnippetBridge.refreshPlugin("bridge.test")
    assertTrue(SnippetRegistry.pluginSnippets("java", "member").isEmpty())
  }
}
