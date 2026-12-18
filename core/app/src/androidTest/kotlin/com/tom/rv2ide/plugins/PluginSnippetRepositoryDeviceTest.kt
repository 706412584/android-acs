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

package com.tom.rv2ide.plugins

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom.rv2ide.lsp.java.providers.snippet.JavaSnippetRepository
import com.tom.rv2ide.lsp.java.providers.snippet.JavaSnippetScope
import com.tom.rv2ide.lsp.snippets.DefaultSnippet
import com.tom.rv2ide.lsp.snippets.SnippetRegistry
import com.tom.rv2ide.lsp.xml.providers.snippet.XML_SNIPPET_SCOPES
import com.tom.rv2ide.lsp.xml.providers.snippet.XmlSnippetRepository
import com.tom.rv2ide.plugins.host.PluginSnippetBridge
import org.appdevforall.codeonthego.plugins.extensions.SnippetContribution
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 01 P1 设备端验证：插件片段经 `SnippetRegistry` 合并进 Java/XML 补全仓库，卸载后消失。
 */
@RunWith(AndroidJUnit4::class)
class PluginSnippetRepositoryDeviceTest {

  @After
  fun cleanUp() {
    SnippetRegistry.unregisterPluginSnippets("devicesnippet")
    SnippetRegistry.clear()
  }

  @Test
  fun javaAndXmlRepositoriesIncludePluginSnippets() {
    JavaSnippetRepository.init()
    XmlSnippetRepository.init()
    val builtInJavaGlobal = JavaSnippetRepository.snippets[JavaSnippetScope.GLOBAL].orEmpty().size

    PluginSnippetBridge.register(
        "devicesnippet",
        listOf(
            SnippetContribution(
                "java",
                "global",
                "plugin_snippet",
                "Plugin snippet",
                listOf("// plugin snippet", "\$0"),
            ),
            SnippetContribution(
                "xml",
                "layout-tag",
                "plugin_xml_snippet",
                "Plugin XML snippet",
                listOf("<PluginView />"),
            ),
        ),
    )

    val javaGlobal = JavaSnippetRepository.snippets[JavaSnippetScope.GLOBAL].orEmpty()
    assertTrue(javaGlobal.any { it.prefix == "plugin_snippet" })
    assertTrue(javaGlobal.size >= builtInJavaGlobal + 1)

    val xmlLayoutTagScope = XML_SNIPPET_SCOPES.first { it.filename == "layout-tag" }
    val xmlLayoutTag = XmlSnippetRepository.snippets[xmlLayoutTagScope].orEmpty()
    assertTrue(xmlLayoutTag.any { it.prefix == "plugin_xml_snippet" })

    // Direct registry registration is also visible (used by other callers/tests).
    SnippetRegistry.registerPluginSnippets(
        "other",
        "java",
        "local",
        listOf(DefaultSnippet("local_plugin", "local", arrayOf("int x = 0;"))),
    )
    assertTrue(
        JavaSnippetRepository.snippets[JavaSnippetScope.LOCAL].orEmpty().any {
          it.prefix == "local_plugin"
        })

    // Unregistering removes plugin snippets while built-ins stay.
    PluginSnippetBridge.refreshPlugin("devicesnippet")
    SnippetRegistry.unregisterPluginSnippets("other")
    assertFalse(
        JavaSnippetRepository.snippets[JavaSnippetScope.GLOBAL].orEmpty().any {
          it.prefix == "plugin_snippet"
        })
    assertTrue(JavaSnippetRepository.snippets[JavaSnippetScope.GLOBAL].orEmpty().size == builtInJavaGlobal)
    assertFalse(
        XmlSnippetRepository.snippets[xmlLayoutTagScope].orEmpty().any {
          it.prefix == "plugin_xml_snippet"
        })
  }
}
