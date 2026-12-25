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
import com.tom.rv2ide.documentation.DocumentationContentSource
import com.tom.rv2ide.documentation.DocumentationDbInstaller
import com.tom.rv2ide.documentation.DocumentationLookup
import com.tom.rv2ide.idetooltips.NoTooltipFoundException
import com.tom.rv2ide.idetooltips.TooltipQuery
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.appdevforall.codeonthego.plugins.PluginContext
import org.appdevforall.codeonthego.plugins.extensions.DocumentationExtension
import org.appdevforall.codeonthego.plugins.extensions.PluginTooltipButton
import org.appdevforall.codeonthego.plugins.extensions.PluginTooltipEntry
import org.appdevforall.codeonthego.plugins.manager.documentation.PluginDocumentationManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 04 Phase 4 设备端验证：插件 Tier 3 文档用数据库共享字典做 brotli 压缩写入 `Content`，
 * 经 `DocumentationContentSource`（真实 `libbrotli.so` + 同一字典）解回原 HTML，tooltip 按钮
 * 指向 `plugin/<id>/...`，`verifyAndRecreateTier3Documentation` 幂等，卸载清理行与代际标记。
 */
@RunWith(AndroidJUnit4::class)
class PluginTier3DocumentationDeviceTest {

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val pluginId = "tier3devicetest"
  private val html = "<!DOCTYPE html><html><body><h1>Tier 3</h1><p>plugin page</p></body></html>"

  private class FakeTier3Plugin : DocumentationExtension {
    override fun initialize(context: PluginContext): Boolean = true

    override fun activate(): Boolean = true

    override fun deactivate(): Boolean = true

    override fun dispose() {}

    override fun getTooltipCategory(): String = "plugin_tier3devicetest"

    override fun getTooltipEntries(): List<PluginTooltipEntry> =
        listOf(
            PluginTooltipEntry(
                tag = "tier3.help",
                summary = "Tier 3 summary",
                detail = "Tier 3 detail",
                buttons =
                    listOf(
                        PluginTooltipButton(
                            description = "Open Tier 3 page",
                            uri = "index.html",
                            order = 1,
                        )),
            ))

    override fun getTier3DocsAssetPath(): String = "docs"
  }

  @Test
  fun tier3DocumentationIsWrittenCompressedReadAndRemoved() {
    DocumentationDbInstaller.ensureInstalled(context)
    val dbFile = context.getDatabasePath("documentation.db")
    val manager = PluginDocumentationManager(context)
    val plugin = FakeTier3Plugin()
    val apk = pluginApk()
    var originalCompression: String? = null
    try {
      // The bundled seed is uncompressed; force the text/html content type to brotli so this
      // exercises dictionary compression exactly like a released content package.
      SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
        db.rawQuery("SELECT compression FROM ContentTypes WHERE value = 'text/html'", null).use { c ->
          if (c.moveToFirst()) originalCompression = c.getString(0)
        }
        db.execSQL("UPDATE ContentTypes SET compression = 'brotli' WHERE value = 'text/html'")
      }

      runBlocking {
        assertTrue(manager.installPluginDocumentation(pluginId, plugin))
        assertTrue(manager.installPluginTier3Documentation(pluginId, plugin, apk.absolutePath))
      }

      val storedBlob =
          SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery(
                "SELECT content FROM Content WHERE path = ?",
                arrayOf("plugin/$pluginId/index.html"),
            ).use { c ->
              assertTrue("Tier 3 Content row should exist", c.moveToFirst())
              c.getBlob(0)
            }
          }
      assertTrue(storedBlob.isNotEmpty())
      assertFalse("brotli row must be compressed", storedBlob.contentEquals(html.toByteArray()))

      val source = DocumentationContentSource(dbFile)
      try {
        val lookup = source.lookup("plugin/$pluginId/index.html")
        assertTrue("expected Found but was $lookup", lookup is DocumentationLookup.Found)
        lookup as DocumentationLookup.Found
        assertEquals("text/html", lookup.content.mimeType)
        assertEquals(html, String(lookup.content.bytes, Charsets.UTF_8))
      } finally {
        source.close()
      }

      SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
        val item = TooltipQuery.queryTooltip(db, "plugin_$pluginId", "tier3.help")
        assertTrue(item.summary.contains("Tier 3 summary"))
        assertEquals(1, item.buttons.size)
        assertEquals("Open Tier 3 page", item.buttons[0].first)
        assertEquals(
            "http://localhost:6174/plugin/$pluginId/index.html",
            item.buttons[0].second,
        )
      }

      // Already at the current compression generation: verify does not rewrite.
      assertTrue(
          runBlocking {
            manager.verifyAndRecreateTier3Documentation(pluginId, plugin, apk.absolutePath)
          })

      assertTrue(runBlocking { manager.removePluginTier3Documentation(pluginId) })
      assertTrue(runBlocking { manager.removePluginDocumentation(pluginId, plugin) })

      SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
        db.rawQuery(
                "SELECT COUNT(*) FROM Content WHERE path = ? OR path LIKE ? ESCAPE '\\'",
                arrayOf("plugin/$pluginId", "plugin/$pluginId/%"),
            )
            .use { c ->
              c.moveToFirst()
              assertEquals(0, c.getInt(0))
            }
        try {
          TooltipQuery.queryTooltip(db, "plugin_$pluginId", "tier3.help")
          throw AssertionError("expected tooltip to be removed")
        } catch (e: NoTooltipFoundException) {
          // expected
        }
      }
    } finally {
      runCatching {
        runBlocking {
          manager.removePluginTier3Documentation(pluginId)
          manager.removePluginDocumentation(pluginId, plugin)
        }
      }
      if (originalCompression != null) {
        runCatching {
          SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL(
                "UPDATE ContentTypes SET compression = ? WHERE value = 'text/html'",
                arrayOf(originalCompression),
            )
          }
        }
      }
      apk.delete()
    }
  }

  private fun pluginApk(): File {
    val file = File(context.cacheDir, "tier3-device-plugin.cgp")
    ZipOutputStream(file.outputStream()).use { zip ->
      zip.putNextEntry(ZipEntry("assets/docs/index.html"))
      zip.write(html.toByteArray(Charsets.UTF_8))
      zip.closeEntry()
    }
    return file
  }
}
