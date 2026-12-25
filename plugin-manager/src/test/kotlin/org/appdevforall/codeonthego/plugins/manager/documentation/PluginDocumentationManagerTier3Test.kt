package org.appdevforall.codeonthego.plugins.manager.documentation

import android.database.sqlite.SQLiteDatabase
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.appdevforall.codeonthego.plugins.PluginContext
import org.appdevforall.codeonthego.plugins.extensions.DocumentationExtension
import org.appdevforall.codeonthego.plugins.extensions.PluginTooltipEntry
import org.appdevforall.codeonthego.utils.BrotliDictionaryCodec
import org.appdevforall.codeonthego.utils.DatabaseVersionResolver
import org.appdevforall.codeonthego.utils.expectsCompressionDictionary
import org.appdevforall.codeonthego.utils.loadCompressionDictionary
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * PluginDocCompat now delegates to core/documentation's real brotli dictionary codec and
 * DatabaseVersionResolver. These cover the dictionary loading rules and the Tier 3 write gate;
 * the actual compressed write/decode round-trip needs brotli4j's Android native library and is
 * covered by the instrumented test in core/app.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class PluginDocumentationManagerTier3Test {
  private val context = RuntimeEnvironment.getApplication()
  private lateinit var dbFile: File

  @Before
  fun setUp() {
    dbFile = context.getDatabasePath("documentation.db")
    dbFile.parentFile?.mkdirs()
    if (dbFile.exists()) dbFile.delete()
  }

  @After
  fun tearDown() {
    if (dbFile.exists()) dbFile.delete()
  }

  private fun createDatabase(
    versionMajor: Int,
    dictionary: ByteArray? = null,
  ): SQLiteDatabase =
    SQLiteDatabase.openOrCreateDatabase(dbFile, null).apply {
      execSQL(
        "CREATE TABLE DocumentationDatabaseVersion (major INTEGER NOT NULL, minor INTEGER NOT NULL, " +
          "patch INTEGER NOT NULL, who TEXT, comment TEXT, changeTime INTEGER NOT NULL)",
      )
      execSQL(
        "INSERT INTO DocumentationDatabaseVersion VALUES (?, 0, 0, 'test', 'test', 1)",
        arrayOf(versionMajor),
      )
      execSQL("CREATE TABLE CompressionDictionary (id INTEGER PRIMARY KEY CHECK (id = 1), data BLOB NOT NULL)")
      if (dictionary != null) {
        execSQL("INSERT INTO CompressionDictionary VALUES (1, ?)", arrayOf(dictionary))
      }
      execSQL("CREATE TABLE ContentTypes (id INTEGER PRIMARY KEY, value TEXT NOT NULL, compression TEXT NOT NULL)")
      execSQL("INSERT INTO ContentTypes VALUES (1, 'text/html', 'brotli')")
      execSQL(
        "CREATE TABLE Content (id INTEGER PRIMARY KEY AUTOINCREMENT, path TEXT NOT NULL UNIQUE, " +
          "languageID INTEGER NOT NULL, content BLOB NOT NULL, contentTypeID INTEGER NOT NULL, templateId INTEGER)",
      )
    }

  @Test
  fun loadsSharedDictionaryForV2AndV3() {
    val dict = "ACS documentation dictionary test v1\nandroid help page".toByteArray()
    createDatabase(versionMajor = 3, dictionary = dict).use { db ->
      assertThat(expectsCompressionDictionary(db)).isTrue()
      assertThat(loadCompressionDictionary(db)).isEqualTo(dict)
      DatabaseVersionResolver.requireKeyedTooltips(db)
    }
    dbFile.delete()
    createDatabase(versionMajor = 2, dictionary = dict).use { db ->
      assertThat(expectsCompressionDictionary(db)).isTrue()
      assertThat(loadCompressionDictionary(db)).isEqualTo(dict)
      val error = runCatching { DatabaseVersionResolver.requireKeyedTooltips(db) }.exceptionOrNull()
      assertThat(error).isInstanceOf(IllegalStateException::class.java)
      assertThat(error).hasMessageThat().contains("version 2")
    }
  }

  @Test
  fun missingShortOrV1DictionariesReadAsNullOrDisabled() {
    createDatabase(versionMajor = 3).use { db ->
      assertThat(expectsCompressionDictionary(db)).isTrue()
      assertThat(loadCompressionDictionary(db)).isNull()
    }
    dbFile.delete()
    createDatabase(versionMajor = 3, dictionary = ByteArray(7) { 1 }).use { db ->
      assertThat(loadCompressionDictionary(db)).isNull()
    }
    dbFile.delete()
    createDatabase(versionMajor = 1, dictionary = ByteArray(16) { 1 }).use { db ->
      assertThat(expectsCompressionDictionary(db)).isFalse()
      assertThat(loadCompressionDictionary(db)).isNull()
    }
    // The codec itself rejects a dictionary shorter than the encoder's 8-byte floor.
    val error = runCatching { BrotliDictionaryCodec(ByteArray(7)) }.exceptionOrNull()
    assertThat(error).isInstanceOf(IllegalArgumentException::class.java)
  }

  @Test
  fun tier3InstallRefusesV2AndMissingDictionary() {
    createDatabase(versionMajor = 2, dictionary = ByteArray(16) { 1 }).close()
    val manager = PluginDocumentationManager(context)
    val plugin = FakeTier3Plugin()
    val apk = pluginApk()
    val installed = runBlocking {
      manager.installPluginTier3Documentation("tier3test", plugin, apk.absolutePath)
    }
    assertThat(installed).isFalse()
    assertThat(contentCount(dbFile)).isEqualTo(0)

    dbFile.delete()
    createDatabase(versionMajor = 3, dictionary = null).close()
    val deferred = runBlocking {
      manager.installPluginTier3Documentation("tier3test", plugin, apk.absolutePath)
    }
    assertThat(deferred).isFalse()
    assertThat(contentCount(dbFile)).isEqualTo(0)
  }

  private fun contentCount(file: File): Int =
    SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
      db.rawQuery("SELECT COUNT(*) FROM Content", null).use { cursor ->
        cursor.moveToFirst()
        cursor.getInt(0)
      }
    }

  private fun pluginApk(): File {
    val file = File(context.cacheDir, "tier3-test-plugin.cgp")
    ZipOutputStream(file.outputStream()).use { zip ->
      zip.putNextEntry(ZipEntry("assets/docs/index.html"))
      zip.write("<html><body>tier 3 page</body></html>".toByteArray())
      zip.closeEntry()
    }
    return file
  }

  private class FakeTier3Plugin : DocumentationExtension {
    override fun initialize(context: PluginContext): Boolean = true

    override fun activate(): Boolean = true

    override fun deactivate(): Boolean = true

    override fun dispose() {}

    override fun getTooltipCategory(): String = "plugin_tier3test"

    override fun getTooltipEntries(): List<PluginTooltipEntry> = emptyList()

    override fun getTier3DocsAssetPath(): String = "docs"
  }
}
