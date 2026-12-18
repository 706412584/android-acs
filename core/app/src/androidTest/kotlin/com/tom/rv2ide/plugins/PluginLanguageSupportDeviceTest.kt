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
import androidx.test.platform.app.InstrumentationRegistry
import com.tom.rv2ide.editor.language.treesitter.TSLanguageRegistry
import com.tom.rv2ide.plugins.host.PluginGrammars
import com.tom.rv2ide.plugins.host.PluginLanguageSupport
import com.tom.rv2ide.plugins.host.PluginTreeSitterLanguage
import java.io.File
import org.appdevforall.codeonthego.plugins.extensions.LanguageDefinition
import org.appdevforall.codeonthego.plugins.extensions.TreeSitterGrammar
import org.appdevforall.codeonthego.plugins.manager.language.PluginLanguageContribution
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 01 P1 设备端验证：插件语言贡献的语法注册/卸载生命周期、宿主扩展名与语法名保护。
 *
 * <p>不加载真实插件 `.so`（factory 创建语言实例时才 dlopen）；覆盖注册表接线与保护规则。
 */
@RunWith(AndroidJUnit4::class)
class PluginLanguageSupportDeviceTest {

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private lateinit var nativeDir: File

  @Before
  fun setUp() {
    nativeDir = File(context.cacheDir, "plugin-lang-native").apply {
      deleteRecursively()
      mkdirs()
    }
    File(nativeDir, "libtree-sitter-devtestlang.so").writeBytes(ByteArray(16))
    PluginLanguageSupport.clear()
  }

  @After
  fun tearDown() {
    PluginLanguageSupport.clear()
    nativeDir.deleteRecursively()
  }

  private fun contribution(
      pluginId: String = "devicelang",
      languageId: String = "devlang",
      extensions: Set<String> = setOf("devtest", "devtest2"),
      grammarName: String = "devtestlang",
      queriesDir: String = "queries",
  ) =
      PluginLanguageContribution(
          pluginId = pluginId,
          definition =
              LanguageDefinition(
                  languageId = languageId,
                  fileExtensions = extensions,
                  grammar = TreeSitterGrammar(grammarName, queriesDir),
              ),
          assets = context.assets,
          nativeLibraryDir = nativeDir,
      )

  @Test
  fun registersAndUnregistersPluginGrammarTypes() {
    val registry = TSLanguageRegistry.instance
    assertFalse(registry.hasLanguage("devtest"))
    assertFalse(registry.hasLanguage("devtest2"))

    PluginLanguageSupport.refresh(listOf(contribution()))
    assertTrue(registry.hasLanguage("devtest"))
    assertTrue(registry.hasLanguage("devtest2"))
    assertTrue(registry.getFactory<PluginTreeSitterLanguage>("devtest") is PluginTreeSitterLanguage.Factory)

    // Disabling the plugin (empty contribution list) removes both extensions.
    PluginLanguageSupport.refresh(emptyList())
    assertFalse(registry.hasLanguage("devtest"))
    assertFalse(registry.hasLanguage("devtest2"))

    // Re-enabling registers again.
    PluginLanguageSupport.refresh(listOf(contribution()))
    assertTrue(registry.hasLanguage("devtest"))
  }

  @Test
  fun refusesHostExtensionsAndDeduplicatesClaims() {
    val registry = TSLanguageRegistry.instance
    PluginLanguageSupport.refresh(
        listOf(
            contribution(
                pluginId = "p1",
                extensions = setOf("kt", "json", "devclaimed"),
            ),
            contribution(
                pluginId = "p2",
                languageId = "other",
                extensions = setOf("devclaimed", "devother"),
                grammarName = "devtestlang",
            ),
        ))
    // Host-highlighted extensions are never claimed by a plugin.
    assertFalse(registry.hasLanguage("kt"))
    assertFalse(registry.hasLanguage("json"))
    assertTrue(registry.hasLanguage("devclaimed"))
    // Second plugin's claim on the already-claimed extension is refused; its own extension works.
    assertTrue(registry.hasLanguage("devother"))
    PluginLanguageSupport.clear()
    assertFalse(registry.hasLanguage("devclaimed"))
    assertFalse(registry.hasLanguage("devother"))
  }

  @Test
  fun hostGrammarNamesCannotBeLoadedByPlugins() {
    val library = File(nativeDir, "libtree-sitter-json.so").apply { writeBytes(ByteArray(16)) }
    val error =
        assertThrows(PluginTreeSitterLanguage.GrammarLoadException::class.java) {
          PluginGrammars.acquire(library, "json")
        }
    assertTrue(error.message!!.contains("IDE's own grammar"))
  }
}
