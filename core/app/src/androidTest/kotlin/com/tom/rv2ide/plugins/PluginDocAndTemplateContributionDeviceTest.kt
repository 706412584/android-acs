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

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tom.rv2ide.documentation.DocumentationDbInstaller
import com.tom.rv2ide.idetooltips.NoTooltipFoundException
import com.tom.rv2ide.idetooltips.TooltipQuery
import com.tom.rv2ide.utils.Environment
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.appdevforall.codeonthego.plugins.PluginContext
import org.appdevforall.codeonthego.plugins.extensions.DocumentationExtension
import org.appdevforall.codeonthego.plugins.extensions.PluginTooltipButton
import org.appdevforall.codeonthego.plugins.extensions.PluginTooltipEntry
import org.appdevforall.codeonthego.plugins.manager.documentation.PluginDocumentationManager
import org.appdevforall.codeonthego.plugins.manager.project.PluginProjectManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 04 Phase 4 + 06 Phase 4 设备端验证：插件文档贡献写入 `documentation.db`（tooltip 写入/清理）与
 * 插件 `.cgt` 模板提取/清理 + 重载监听。
 */
@RunWith(AndroidJUnit4::class)
class PluginDocAndTemplateContributionDeviceTest {

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val pluginId = "devicetest"

  private class FakeDocPlugin : DocumentationExtension {
    var uninstalled = false

    override fun initialize(context: PluginContext): Boolean = true

    override fun activate(): Boolean = true

    override fun deactivate(): Boolean = true

    override fun dispose() {}

    override fun getTooltipCategory(): String = "plugin_devicetest"

    override fun getTooltipEntries(): List<PluginTooltipEntry> =
        listOf(
            PluginTooltipEntry(
                tag = "demo.tag",
                summary = "Plugin summary",
                detail = "Plugin detail",
                buttons =
                    listOf(
                        PluginTooltipButton(description = "Open page", uri = "index.html", order = 1),
                    ),
            ))

    override fun onDocumentationUninstall() {
      uninstalled = true
    }
  }

  @Test
  fun pluginDocumentationIsWrittenAndRemovedFromDocumentationDb() {
    runBlocking {
      DocumentationDbInstaller.ensureInstalled(context)
      val manager = PluginDocumentationManager(context)
      val plugin = FakeDocPlugin()
      try {
        assertTrue(manager.installPluginDocumentation(pluginId, plugin))

        val db = context.getDatabasePath("documentation.db")
        SQLiteDatabase.openDatabase(db.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { d ->
          val item = TooltipQuery.queryTooltip(d, "plugin_$pluginId", "demo.tag")
          assertTrue(item.summary.contains("Plugin summary"))
          // Disclaimer is localized (device locale may be zh or en).
          assertTrue(
              item.summary.contains("third-party plugin authors") ||
                  item.summary.contains("第三方插件作者"))
          assertTrue(item.detail.startsWith("Plugin detail"))
          assertEquals(1, item.buttons.size)
          assertEquals("Open page", item.buttons[0].first)
          assertEquals(
              "http://localhost:6174/plugin/$pluginId/index.html", item.buttons[0].second)
        }

        assertTrue(manager.removePluginDocumentation(pluginId, plugin))
        assertTrue(plugin.uninstalled)
        SQLiteDatabase.openDatabase(db.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { d ->
          try {
            TooltipQuery.queryTooltip(d, "plugin_$pluginId", "demo.tag")
            throw AssertionError("expected tooltip to be removed")
          } catch (e: NoTooltipFoundException) {
            // expected
          }
        }
      } finally {
        runCatching { manager.removePluginDocumentation(pluginId, plugin) }
      }
    }
  }

  @Test
  fun pluginBundledTemplatesAreExtractedCleanedAndNotified() {
    val manager = PluginProjectManager.getInstance()
    var reloads = 0
    manager.setTemplateReloadListener { reloads++ }
    val cgtBytes = buildCgt()
    val loader =
        object : ClassLoader() {
          override fun getResourceAsStream(name: String): InputStream? =
              when (name) {
                "templates/" -> ByteArrayInputStream("demo.cgt\n".toByteArray(Charsets.UTF_8))
                "templates/demo.cgt" -> ByteArrayInputStream(cgtBytes)
                else -> null
              }
        }
    val extracted = File(Environment.TEMPLATES_DIR, "plugin_${pluginId}_demo.cgt")
    try {
      manager.extractBundledCgtTemplates(pluginId, loader)
      assertTrue("plugin template should be extracted", extracted.isFile)
      assertEquals(cgtBytes.size.toLong(), extracted.length())
      assertEquals(1, reloads)

      // Re-extract identical bytes: still present, no error.
      manager.extractBundledCgtTemplates(pluginId, loader)
      assertTrue(extracted.isFile)
      assertEquals(2, reloads)

      manager.cleanupPluginTemplates(pluginId, emptyList())
      assertFalse("plugin template should be cleaned up", extracted.exists())
      assertEquals(3, reloads)
    } finally {
      extracted.delete()
      manager.setTemplateReloadListener(null)
    }
  }

  private fun buildCgt(): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
      zip.putNextEntry(ZipEntry("templates.json"))
      zip.write("""{"templates": [{"path": "Demo"}]}""".toByteArray())
      zip.closeEntry()
      zip.putNextEntry(ZipEntry("Demo/template/template.json"))
      zip.write("""{"name": "Demo Template", "version": "1.0"}""".toByteArray())
      zip.closeEntry()
    }
    return out.toByteArray()
  }
}
