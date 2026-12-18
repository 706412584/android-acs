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

package com.tom.rv2ide.idetooltips

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 04 Phase 3 设备端验证：tooltip 查询（keyed v3 schema / 按钮排序与前缀 / 版本门禁 / 首批 tag 覆盖率）。
 */
@RunWith(AndroidJUnit4::class)
class TooltipQueryDeviceTest {

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val workDir: File by lazy {
    File(context.cacheDir, "idetooltips-device-test").apply {
      deleteRecursively()
      mkdirs()
    }
  }

  @Test
  fun queriesTooltipAndButtonsFromKeyedSchema() {
    val file = File(workDir, "tooltips.db")
    if (file.exists()) file.delete()
    SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
      db.execSQL("CREATE TABLE DocumentationDatabaseVersion (major INTEGER, minor INTEGER, patch INTEGER, who TEXT, comment TEXT, changeTime INTEGER)")
      db.execSQL("INSERT INTO DocumentationDatabaseVersion VALUES (3, 0, 0, 'test', '', 1)")
      db.execSQL("CREATE TABLE LastChange (documentationSet TEXT, changeTime TEXT, who TEXT)")
      db.execSQL("INSERT INTO LastChange VALUES ('wholedb', '2026-12-18', 'test')")
      db.execSQL("CREATE TABLE TooltipCategories (id INTEGER PRIMARY KEY, category TEXT NOT NULL)")
      db.execSQL("CREATE TABLE TooltipTexts (id INTEGER PRIMARY KEY AUTOINCREMENT, summary TEXT NOT NULL, detail TEXT NOT NULL)")
      db.execSQL("CREATE TABLE Tooltips (id INTEGER NOT NULL, categoryId INTEGER NOT NULL, tag TEXT NOT NULL, PRIMARY KEY (categoryId, tag)) WITHOUT ROWID")
      db.execSQL("CREATE TABLE TooltipButtonNumbers (id INTEGER PRIMARY KEY)")
      db.execSQL("CREATE TABLE TooltipButtonDescriptions (id INTEGER PRIMARY KEY, description TEXT NOT NULL)")
      db.execSQL("CREATE TABLE TooltipButtonUris (id INTEGER PRIMARY KEY, uri TEXT NOT NULL)")
      db.execSQL(
          "CREATE TABLE TooltipButtons (tooltipId INTEGER NOT NULL, buttonNumberId INTEGER NOT NULL, descriptionId INTEGER NOT NULL, uriId INTEGER NOT NULL, PRIMARY KEY (tooltipId, buttonNumberId)) WITHOUT ROWID")
      db.execSQL("INSERT INTO TooltipCategories VALUES (1, 'ide')")
      db.execSQL("INSERT INTO TooltipTexts (id, summary, detail) VALUES (10, 'Build it', 'Runs the build')")
      db.execSQL("INSERT INTO Tooltips VALUES (10, 1, 'main_build')")
      db.execSQL("INSERT INTO TooltipButtonNumbers VALUES (1), (2)")
      db.execSQL("INSERT INTO TooltipButtonDescriptions VALUES (1, 'Second'), (2, 'First')")
      db.execSQL("INSERT INTO TooltipButtonUris VALUES (1, 'i/second.html'), (2, 'https://example.com/x')")
      db.execSQL("INSERT INTO TooltipButtons VALUES (10, 1, 1, 1), (10, 2, 2, 2)")

      val item = TooltipQuery.queryTooltip(db, "ide", "main_build")
      assertEquals(10, item.id)
      assertEquals(10, item.rowId)
      assertEquals("Build it", item.summary)
      assertEquals("Runs the build", item.detail)
      assertEquals("2026-12-18 test", item.lastChange)
      assertEquals(2, item.buttons.size)
      // Ordered by buttonNumberId, not insertion order; relative uri gets the local server prefix.
      assertEquals("Second" to "http://localhost:6174/i/second.html", item.buttons[0])
      assertEquals("First" to "https://example.com/x", item.buttons[1])

      try {
        TooltipQuery.queryTooltip(db, "ide", "missing_tag")
        throw AssertionError("expected NoTooltipFoundException")
      } catch (e: NoTooltipFoundException) {
        // expected
      }
    }
  }

  @Test
  fun requiresVersion3ForKeyedTooltips() {
    val file = File(workDir, "tooltips-v2.db")
    if (file.exists()) file.delete()
    SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
      db.execSQL("CREATE TABLE DocumentationDatabaseVersion (major INTEGER, minor INTEGER, patch INTEGER, who TEXT, comment TEXT, changeTime INTEGER)")
      db.execSQL("INSERT INTO DocumentationDatabaseVersion VALUES (2, 0, 0, 'test', '', 1)")
      try {
        TooltipQuery.queryTooltip(db, "ide", "main_build")
        throw AssertionError("expected IllegalStateException for version < 3")
      } catch (e: IllegalStateException) {
        assertTrue(e.message!!.contains("need 3 or later"))
      }
    }
  }

  @Test
  fun seedDatabaseCoversAllTooltipTags() {
    val seed = File(workDir, "seed.db")
    context.assets.open("data/common/docdb/documentation.db").use { input ->
      seed.outputStream().use { output -> input.copyTo(output) }
    }
    SQLiteDatabase.openDatabase(seed.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
      for (tag in TooltipTag.ALL) {
        val item = TooltipQuery.queryTooltip(db, TooltipCategory.IDE, tag)
        assertTrue("tag $tag summary should not be blank", item.summary.isNotBlank())
        for ((_, uri) in item.buttons) {
          assertTrue("button uri should be local: $uri", uri.startsWith("http://localhost:6174/"))
          val path = uri.removePrefix("http://localhost:6174/")
          db.rawQuery("SELECT 1 FROM Content WHERE path = ?", arrayOf(path)).use { cursor ->
            assertTrue("button uri '$uri' should resolve to a Content row", cursor.moveToFirst())
          }
        }
      }
      // Every tag the UI can show has a row; an unknown tag is a miss.
      assertNotNull(ToolTipManager.getTooltip(seed, TooltipCategory.IDE, TooltipTag.MAIN_BUILD))
      assertNull(ToolTipManager.getTooltip(seed, TooltipCategory.IDE, "not_a_real_tag"))
      assertNull(ToolTipManager.getTooltip(File(workDir, "missing.db"), TooltipCategory.IDE, TooltipTag.MAIN_BUILD))
    }
  }
}
