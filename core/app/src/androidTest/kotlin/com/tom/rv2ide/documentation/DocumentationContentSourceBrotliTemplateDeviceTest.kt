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

package com.tom.rv2ide.documentation

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tom.rv2ide.documentation.utils.BrotliDictionaryCodec
import com.tom.rv2ide.documentation.utils.toDirectByteBuffer
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 04 Phase 3 设备端验证：真实 `libbrotli.so`（brotli4j）按共享字典解码 `brotli` 行，
 * 以及 Pebble 模板渲染（`templateId > 0`、`include`、`renderNamedTemplate`、缺失模板报错）。
 */
@RunWith(AndroidJUnit4::class)
class DocumentationContentSourceBrotliTemplateDeviceTest {

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val workDir: File by lazy {
    File(context.cacheDir, "docdb-brotli-template-test").apply {
      deleteRecursively()
      mkdirs()
    }
  }
  private lateinit var dbFile: File
  private lateinit var source: DocumentationContentSource
  private val dictionaryBytes = "ACS documentation dictionary test v1\nandroid help page ".toByteArray()
  private val codec by lazy { BrotliDictionaryCodec(toDirectByteBuffer(dictionaryBytes)) }

  private val html = "<!DOCTYPE html><html><body><h1>Brotli Page</h1><p>decoded with dictionary</p></body></html>"
  private val templateText = "<html><body><h1>{{ title }}</h1>{% include \"partial.peb\" %}</body></html>"
  private val partialText = "<p>{{ message }}</p>"

  @Before
  fun setUp() {
    dbFile = File(workDir, "docs.db")
    if (dbFile.exists()) dbFile.delete()
    codec.warmUp()
    SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
      db.execSQL("CREATE TABLE DocumentationDatabaseVersion (major INTEGER, minor INTEGER, patch INTEGER, who TEXT, comment TEXT, changeTime INTEGER)")
      db.execSQL("INSERT INTO DocumentationDatabaseVersion VALUES (3, 0, 0, 'test', '', 1)")
      db.execSQL("CREATE TABLE LastChange (documentationSet TEXT, changeTime TEXT, who TEXT)")
      db.execSQL("INSERT INTO LastChange VALUES ('wholedb', '2026-12-18', 'test')")
      db.execSQL("CREATE TABLE CompressionDictionary (id INTEGER PRIMARY KEY CHECK (id = 1), data BLOB NOT NULL)")
      db.execSQL("INSERT INTO CompressionDictionary VALUES (1, ?)", arrayOf(dictionaryBytes))
      db.execSQL("CREATE TABLE Languages (id INTEGER PRIMARY KEY, value TEXT NOT NULL)")
      db.execSQL("INSERT INTO Languages VALUES (1, 'EN-us')")
      db.execSQL("CREATE TABLE ContentTypes (id INTEGER PRIMARY KEY, value TEXT NOT NULL, compression TEXT NOT NULL)")
      db.execSQL("INSERT INTO ContentTypes VALUES (1, 'text/html', 'brotli'), (2, 'application/json', 'brotli'), (3, 'text/plain', 'none')")
      db.execSQL("CREATE TABLE Content (id INTEGER PRIMARY KEY AUTOINCREMENT, path TEXT NOT NULL UNIQUE, languageID INTEGER NOT NULL, content BLOB NOT NULL, contentTypeID INTEGER NOT NULL, templateId INTEGER)")
      db.execSQL("CREATE TABLE Templates (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL UNIQUE, content BLOB NOT NULL)")

      db.execSQL(
          "INSERT INTO Content (path, languageID, content, contentTypeID, templateId) VALUES (?, 1, ?, 1, 0)",
          arrayOf("i/compressed.html", codec.compress(html.toByteArray())))
      db.execSQL(
          "INSERT INTO Content (path, languageID, content, contentTypeID, templateId) VALUES (?, 1, ?, 2, 1)",
          arrayOf("i/templated.html", codec.compress("""{"title":"Hello","message":"World"}""".toByteArray())))
      db.execSQL(
          "INSERT INTO Content (path, languageID, content, contentTypeID, templateId) VALUES (?, 1, ?, 3, 0)",
          arrayOf("i/plain.txt", "plain content".toByteArray()))
      db.execSQL(
          "INSERT INTO Templates (name, content) VALUES (?, ?)",
          arrayOf("test-page.peb", codec.compress(templateText.toByteArray())))
      db.execSQL(
          "INSERT INTO Templates (name, content) VALUES (?, ?)",
          arrayOf("partial.peb", codec.compress(partialText.toByteArray())))
    }
    source = DocumentationContentSource(dbFile)
  }

  @After
  fun tearDown() {
    runCatching { source.close() }
    dbFile.delete()
  }

  @Test
  fun decodesBrotliRowsWithSharedDictionary() {
    val result = source.lookup("i/compressed.html")
    assertTrue("expected Found but was $result", result is DocumentationLookup.Found)
    result as DocumentationLookup.Found
    assertEquals("text/html", result.content.mimeType)
    assertEquals(html, String(result.content.bytes, Charsets.UTF_8))

    val plain = source.lookup("i/plain.txt")
    assertTrue(plain is DocumentationLookup.Found)
    assertEquals("plain content", String((plain as DocumentationLookup.Found).content.bytes))

    assertEquals(DocumentationLookup.NotFound, source.lookup("i/missing.html"))
  }

  @Test
  fun rendersTemplatedRowsAndNamedTemplates() {
    val result = source.lookup("i/templated.html")
    assertTrue("expected Found but was $result", result is DocumentationLookup.Found)
    val rendered = String((result as DocumentationLookup.Found).content.bytes, Charsets.UTF_8)
    assertTrue("rendered was: $rendered", rendered.contains("<h1>Hello</h1>"))
    assertTrue("rendered was: $rendered", rendered.contains("<p>World</p>"))

    val named =
        String(
            source.renderNamedTemplate("test-page.peb", "/direct") {
              """{"title":"T","message":"M"}""".toByteArray()
            },
            Charsets.UTF_8)
    assertTrue(named.contains("<h1>T</h1>"))
    assertTrue(named.contains("<p>M</p>"))

    try {
      source.renderNamedTemplate("missing.peb", "/missing") { "{}".toByteArray() }
      throw AssertionError("expected TemplateRenderException for missing template")
    } catch (e: TemplateRenderException) {
      assertNotNull(e.message)
    }
  }
}
