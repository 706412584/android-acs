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
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.ToNumberPolicy
import com.google.gson.reflect.TypeToken
import com.tom.rv2ide.documentation.utils.BrotliDictionaryCodec
import com.tom.rv2ide.documentation.utils.DatabaseVersionResolver
import com.tom.rv2ide.documentation.utils.expectsCompressedTemplates
import com.tom.rv2ide.documentation.utils.loadCompressionDictionary
import io.pebbletemplates.pebble.PebbleEngine
import io.pebbletemplates.pebble.error.PebbleException
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.SequenceInputStream
import java.io.StringWriter
import java.net.URLDecoder
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import org.slf4j.LoggerFactory

/**
 * One row of documentation content, decoded and rendered, ready to send.
 *
 * Deliberately not a data class: generated equality over a [ByteArray] compares identity, which is
 * never what a caller means.
 */
class DocumentationContent(
    val bytes: ByteArray,
    val mimeType: String,
)

/** What a [DocumentationContentSource.lookup] found for a path. */
sealed interface DocumentationLookup {
  data class Found(val content: DocumentationContent) : DocumentationLookup

  data object NotFound : DocumentationLookup

  /** The path matched more than one row, which means the database is corrupt. */
  data class Ambiguous(val rowCount: Int) : DocumentationLookup

  /** The read itself failed. */
  data class Failed(val cause: Exception) : DocumentationLookup
}

/**
 * A template could not be loaded, parsed or rendered.
 *
 * Exists so a caller can tell a template diagnostic apart from every other failure on the serving
 * path: only a template failure's message is safe to send in an HTTP response body, because it
 * names a template, while a `SQLiteException` carries SQL text and a closed-database error carries
 * the database's filesystem path.
 */
class TemplateRenderException(
    message: String?,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)

/**
 * What [DocumentationContentSource.lookupRequestPath] found, plus the path form that produced it,
 * so a transport reporting a miss or a corrupt row can quote the string that was actually queried.
 */
data class RequestLookup(
    val queriedPath: String,
    val lookup: DocumentationLookup,
)

/**
 * Reads documentation content out of `documentation.db`: row lookup, reassembly of chunked rows,
 * the shared-dictionary Brotli decode, Pebble template rendering, and the swap to a newer database
 * dropped on the sdcard.
 *
 * <p>Ported from CodeOnTheGo `documentation/DocumentationContentSource.kt` (GPL-3.0).
 *
 * One pipeline with two callers: `WebServer`, which wraps it in HTTP, and
 * [DocumentationRequestInterceptor], which answers a WebView in-process with no socket at all.
 *
 * Thread-safe: [lookup] and [withDatabase] hold a read lock for the whole read, and a swap takes
 * the write lock, since swapping closes the handle a reader could be using. Readers never block
 * each other.
 *
 * @param debugDatabaseFile Developer override (e.g. `/sdcard/Download/documentation.db`); null in
 *   release builds. Compared by `(lastModified, size)` rather than mtime alone, so an `adb push`
 *   that preserves an older mtime still swaps when the size changed (still run `touch` when only
 *   the content changed at the same size).
 */
class DocumentationContentSource(
    private val databaseFile: File,
    private val debugDatabaseFile: File? = null,
    debugCheckIntervalMs: Long = 1_000,
) : Closeable {

  private val log = LoggerFactory.getLogger(DocumentationContentSource::class.java)

  private val databaseLock = ReentrantReadWriteLock()

  // Read without the lock in the open-on-demand check, hence volatile.
  @Volatile private var database: SQLiteDatabase? = null

  // Terminal: openIfNeeded() refuses once this is set, so a straggler call after close() cannot
  // silently reopen a handle nothing will ever close.
  @Volatile private var closed = false

  @Volatile private var databaseTimestamp: Long = -1

  @Volatile private var databaseSize: Long = -1

  // Which file the active handle was opened on, so the rewrite check knows whether the installed
  // file is the one being served.
  @Volatile private var activeDatabasePath: String? = null

  /** Bumped on every swap. Observable a test asserts a swap happened on. */
  @Volatile
  var generation: Long = 0
    private set

  // A debug database whose swap already failed, so a corrupt or unreadable one is not reopened on
  // every check. A newer copy has a different timestamp and is retried.
  @Volatile private var failedDebugSwapTimestamp: Long = -1

  @Volatile private var failedDebugSwapSize: Long = -1

  // Same idea for the installed file: a reopen that failed -- typically because an installer is
  // still streaming into it -- is not retried until the file moves again.
  @Volatile private var failedInstalledSwapTimestamp: Long = -1

  @Volatile private var failedInstalledSwapSize: Long = -1

  // Decodes Content's brotli rows against the shared dictionary they were compressed with. Built on
  // the first read that needs it after a swap rather than eagerly, then cached for that database.
  private var codec: BrotliDictionaryCodec? = null
  private var codecStale = true

  // Whether the active database's templates are Brotli-compressed (documentation version 3 on), or
  // null until its first render asks. Cleared on every swap.
  @Volatile private var templatesCompressed: Boolean? = null

  private val templateLoader =
      DatabaseTemplateLoader({ database }) { db, body ->
        if (templatesCompressed(db)) {
          codec(db).decompress(ByteArrayInputStream(body))
        } else {
          body
        }
      }

  private val pebbleEngine =
      PebbleEngine.Builder()
          .loader(templateLoader)
          .maxRenderedSize(MAX_RENDERED_CHARS)
          .build()

  // Template names by id, for the active database.
  private val templateNames = ConcurrentHashMap<Int, String>()

  private val gson: Gson =
      GsonBuilder().setObjectToNumberStrategy(ToNumberPolicy.LONG_OR_DOUBLE).create()

  private val templateContextType = object : TypeToken<Map<String, Any>>() {}.type

  private val debugCheckIntervalNanos = TimeUnit.MILLISECONDS.toNanos(debugCheckIntervalMs)

  // One interval in the past, so the first lookup still checks for a changed database. The one
  // gate covers both stats: the sdcard debug file and the installed file's rewrite check.
  private val lastSwapCheckNanos = AtomicLong(System.nanoTime() - debugCheckIntervalNanos)

  /**
   * Opens the installed documentation database if it is not already open.
   *
   * @throws IllegalStateException If this source has been closed.
   */
  fun open() {
    databaseLock.write {
      check(!closed) { "documentation content source for '$databaseFile' is closed" }
      if (database != null) return@write
      switchToDatabase(
          databaseFile.absolutePath,
          timestampOf(databaseFile),
          sizeOf(databaseFile),
      )
    }
  }

  /**
   * Looks up documentation content by path.
   *
   * @param path The documentation path to query.
   * @return The matching content, or an outcome indicating that no match was found, an ambiguous
   *   match exists, or reading failed.
   */
  fun lookup(path: String): DocumentationLookup =
      readLocked(path) { database -> readContent(database, path) }

  private fun readLocked(
      path: String,
      block: (SQLiteDatabase) -> DocumentationLookup,
  ): DocumentationLookup {
    // Both of these take the write lock when they act, so they run before the read lock below:
    // a ReentrantReadWriteLock does not upgrade.
    if (!openIfNeeded()) return DocumentationLookup.NotFound
    swapDatabaseIfChanged()

    return databaseLock.read {
      val database = database ?: return@read DocumentationLookup.NotFound
      try {
        block(database)
      } catch (e: Exception) {
        log.error("Cannot read '{}'", path, e)
        DocumentationLookup.Failed(e)
      }
    }
  }

  /**
   * Looks up a request path, retrying with a percent-decoded path when the raw path is not found.
   *
   * @param rawPath The request path as received from the client.
   * @return The path used for the successful lookup and its result.
   */
  fun lookupRequestPath(rawPath: String): RequestLookup {
    val raw = lookup(rawPath)
    if (raw !is DocumentationLookup.NotFound) return RequestLookup(rawPath, raw)

    // 较新的已安装内容包可能仍只有英文；进程内和本地 HTTP 服务都回退到原页。
    if (rawPath.startsWith("i/") && rawPath.endsWith(".zh.html")) {
      val original = rawPath.removeSuffix(".zh.html") + ".html"
      return RequestLookup(original, lookup(original))
    }
    val decodedPath = decodeRequestPath(rawPath)
    if (decodedPath != rawPath) {
      val decoded = lookup(decodedPath)
      if (decoded !is DocumentationLookup.NotFound) return RequestLookup(decodedPath, decoded)
    }
    return RequestLookup(rawPath, DocumentationLookup.NotFound)
  }

  /** Decodes a request path while preserving literal plus signs. */
  private fun decodeRequestPath(path: String): String =
      try {
        URLDecoder.decode(path.replace("+", "%2B"), "UTF-8")
      } catch (e: IllegalArgumentException) {
        // A malformed escape ("%zz") is not a reason to fail the request: the caller has already
        // looked the path up verbatim, so there is simply no fallback form left to try.
        log.warn("Cannot decode request path '{}'; using it as-is.", path, e)
        path
      }

  /** Ensures the database is open and applies any pending database changes (test seam). */
  fun refreshDatabase() {
    if (!openIfNeeded()) return
    swapDatabaseIfChanged()
  }

  /**
   * Applies a pending database replacement immediately, bypassing the usual swap-check interval.
   * Called after a content package is installed so the next lookup serves the new database.
   */
  fun reload() {
    if (!openIfNeeded()) return
    swapDatabaseIfChanged(force = true)
  }

  /**
   * Executes [block] with the active documentation database while holding the read lock.
   *
   * @throws IllegalStateException If the database cannot be opened or the source is closed.
   */
  fun <T> withDatabase(block: (SQLiteDatabase) -> T): T {
    check(openIfNeeded()) { "documentation database '$databaseFile' is not open" }
    swapDatabaseIfChanged()

    return databaseLock.read {
      val database = checkNotNull(database) { "documentation database '$databaseFile' is not open" }
      block(database)
    }
  }

  /**
   * Renders the named template using the supplied JSON context.
   *
   * [contextJson] builds the payload from the same database the template is then loaded from,
   * under one acquisition.
   *
   * @param name The template's `Templates.name`.
   * @param path The path associated with the rendering request for diagnostics.
   * @return The rendered content encoded as UTF-8 bytes.
   */
  fun renderNamedTemplate(
      name: String,
      path: String,
      contextJson: (SQLiteDatabase) -> ByteArray,
  ): ByteArray = withDatabase { database -> renderNamed(database, name, contextJson(database), path) }

  /**
   * Clears all cached templates, compiled and by name.
   *
   * Takes the write lock, which `ReentrantReadWriteLock` will not upgrade to from a read hold, so
   * `withDatabase { clearTemplateCache() }` deadlocks that thread permanently.
   */
  fun clearTemplateCache() =
      databaseLock.write {
        templateNames.clear()
        pebbleEngine.templateCache.invalidateAll()
        pebbleEngine.tagCache.invalidateAll()
      }

  /** Closes the handle for good: no later call reopens it. */
  override fun close() {
    databaseLock.write {
      closed = true
      try {
        database?.close()
      } catch (e: Exception) {
        log.error("Cannot close the documentation database", e)
      }
      database = null
    }
  }

  private fun openIfNeeded(): Boolean {
    if (closed) return false
    if (database != null) return true

    return try {
      open()
      database != null
    } catch (e: Exception) {
      log.error("Cannot open the documentation database '{}'", databaseFile, e)
      false
    }
  }

  /** Reads and processes documentation content for a path. */
  private fun readContent(
      database: SQLiteDatabase,
      path: String,
  ): DocumentationLookup {
    database.rawQuery(CONTENT_QUERY, arrayOf(path)).use { cursor ->
      if (cursor.count == 0) return DocumentationLookup.NotFound
      if (cursor.count != 1) return DocumentationLookup.Ambiguous(cursor.count)

      cursor.moveToFirst()
      val firstChunk = cursor.getBlob(0)
      val mimeType = cursor.getString(1)
      val compression = cursor.getString(2)
      val templateId = cursor.getInt(3)

      val decoded = decodeRow(database, path, firstChunk, compression)
      val bytes = if (templateId > 0) render(database, templateId, decoded, path) else decoded
      return DocumentationLookup.Found(DocumentationContent(bytes, mimeType))
    }
  }

  /** A row's content: its chunks joined, and Brotli-decoded when its content type says so. */
  private fun decodeRow(
      database: SQLiteDatabase,
      path: String,
      firstChunk: ByteArray,
      compression: String,
  ): ByteArray {
    val chunks = readChunks(database, path, firstChunk)
    return when {
      compression.equals("brotli", ignoreCase = true) ->
          codec(database).decompress(chunksAsStream(chunks))
      compression.equals("none", ignoreCase = true) -> joinChunks(chunks)
      else ->
          throw UnsupportedOperationException(
              "Unsupported documentation compression '$compression' for path '$path'")
    }
  }

  private fun render(
      database: SQLiteDatabase,
      templateId: Int,
      contextJson: ByteArray,
      path: String,
  ): ByteArray {
    val name =
        templateNames.getOrPut(templateId) {
          if (log.isDebugEnabled) {
            log.debug("Template name cache miss for id {}, path '{}'.", templateId, path)
          }
          templateName(database, templateId, path)
        }
    return renderNamed(database, name, contextJson, path)
  }

  private fun renderNamed(
      database: SQLiteDatabase,
      name: String,
      contextJson: ByteArray,
      path: String,
  ): ByteArray {
    // Resolved here, before the engine runs, so a failure to read the version arrives as itself
    // rather than inside the loader.
    templatesCompressed(database)

    val contextString = contextJson.toString(Charsets.UTF_8)
    if (contextString.isBlank() || contextString.trim() == "null") {
      throw TemplateRenderException(
          "Template '$name' has empty or null JSON context, for path '$path'")
    }
    val context: Map<String, Any> = gson.fromJson(contextString, templateContextType)

    return try {
      StringWriter().also { pebbleEngine.getTemplate(name).evaluate(it, context) }.toString().toByteArray()
    } catch (e: PebbleException) {
      val message = if (e.fileName == null && e.lineNumber == null) e.pebbleMessage else e.message
      throw TemplateRenderException(message, e)
    } catch (e: StackOverflowError) {
      throw TemplateRenderException(
          "Rendering template '$name' overflowed the stack; check for a reference cycle between templates",
          e)
    }
  }

  /** Whether [database]'s templates are Brotli-compressed, asked once per database. */
  private fun templatesCompressed(database: SQLiteDatabase): Boolean =
      templatesCompressed ?: expectsCompressedTemplates(database).also { templatesCompressed = it }

  private fun templateName(
      database: SQLiteDatabase,
      templateId: Int,
      path: String,
  ): String =
      try {
        database.rawQuery("SELECT name FROM Templates WHERE id = ?", arrayOf(templateId.toString())).use { cursor ->
          when {
            cursor.count > 1 ->
                throw TemplateRenderException(
                    "Template ID $templateId is shared by more than one template")
            !cursor.moveToFirst() ->
                throw TemplateRenderException(
                    "Template ID $templateId not found in the database, for path '$path'")
            else ->
                cursor.getString(0)
                    ?: throw TemplateRenderException(
                        "Template ID $templateId has no name, for path '$path'")
          }
        }
      } catch (e: TemplateRenderException) {
        throw e
      } catch (e: RuntimeException) {
        throw TemplateRenderException("Cannot read the template for ID $templateId", e)
      }

  private fun codec(database: SQLiteDatabase): BrotliDictionaryCodec =
      synchronized(this) {
        var current = codec
        if (codecStale || current == null) {
          current = BrotliDictionaryCodec(loadCompressionDictionary(database))
          codec = current
          codecStale = false
        }
        current
      }

  /**
   * Content over [CONTENT_CHUNK_SIZE] is split across rows named `path-1`, `path-2`, ... The
   * chunks stay a list rather than being concatenated while reading.
   */
  private fun readChunks(
      database: SQLiteDatabase,
      path: String,
      firstChunk: ByteArray,
  ): List<ByteArray> {
    val chunks = mutableListOf(firstChunk)
    if (firstChunk.size != CONTENT_CHUNK_SIZE) return chunks

    var chunkNumber = 1
    var chunk = firstChunk
    while (chunk.size == CONTENT_CHUNK_SIZE) {
      database.rawQuery(CHUNK_QUERY, arrayOf("$path-$chunkNumber")).use { cursor ->
        if (!cursor.moveToFirst()) return chunks
        chunk = cursor.getBlob(0)
        chunks.add(chunk)
        chunkNumber++
      }
    }
    return chunks
  }

  /** Applies a pending database replacement when the active database file is stale. */
  private fun swapDatabaseIfChanged(force: Boolean = false) {
    if (!force && !swapCheckDue()) return
    if (swapDebugDatabaseIfNewer()) return
    reopenInstalledDatabaseIfRewritten()
  }

  /** Whether a database change check is due; claims the check interval when permitted. */
  private fun swapCheckDue(): Boolean {
    val now = System.nanoTime()
    val last = lastSwapCheckNanos.get()
    if (now - last < debugCheckIntervalNanos) return false
    return lastSwapCheckNanos.compareAndSet(last, now)
  }

  /**
   * Checks for a newer debug database and switches to it when available.
   *
   * @return `true` if a newer debug database was found and processed, or if an active debug
   *   database was removed and the installed one was restored; `false` otherwise.
   */
  private fun swapDebugDatabaseIfNewer(): Boolean {
    val debugFile = debugDatabaseFile ?: return false

    // A debug override that was removed returns to the installed database on the next check.
    if (activeDatabasePath == debugFile.absolutePath && !debugFile.isFile) {
      databaseLock.write {
        if (activeDatabasePath == debugFile.absolutePath && !debugFile.isFile) {
          try {
            switchToDatabase(
                databaseFile.absolutePath,
                timestampOf(databaseFile),
                sizeOf(databaseFile),
            )
            failedDebugSwapTimestamp = -1
            failedDebugSwapSize = -1
            log.info(
                "Debug database '{}' was removed; switched back to the installed database '{}'.",
                debugFile,
                databaseFile,
            )
          } catch (e: Exception) {
            log.error("Cannot switch back to the installed database '{}'", databaseFile, e)
          }
        }
      }
      return true
    }

    val debugTimestamp = timestampOf(debugFile)
    val debugSize = sizeOf(debugFile)
    if (debugTimestamp < 0) return false
    // Newer when the timestamp moved forward, or when the size differs even if `adb push` kept
    // an older mtime (the documented `adb push` + `touch` caveat).
    val debugIsNewer = debugTimestamp > databaseTimestamp || debugSize != databaseSize
    if (!debugIsNewer) return false
    if (debugTimestamp == failedDebugSwapTimestamp && debugSize == failedDebugSwapSize) {
      return false
    }

    databaseLock.write {
      // Another thread may have swapped while this one waited for the lock.
      if (debugTimestamp == failedDebugSwapTimestamp && debugSize == failedDebugSwapSize) {
        return@write
      }
      if (!(debugTimestamp > databaseTimestamp || debugSize != databaseSize)) return@write

      try {
        switchToDatabase(debugFile.absolutePath, debugTimestamp, debugSize)
        failedDebugSwapTimestamp = -1
        failedDebugSwapSize = -1
        log.info("Swapped to the debug database '{}'.", debugFile)
      } catch (e: Exception) {
        failedDebugSwapTimestamp = debugTimestamp
        failedDebugSwapSize = debugSize
        log.error(
            "Cannot swap to debug database '{}'; ignoring it until it changes.",
            debugFile,
            e,
        )
      }
    }
    return true
  }

  /** Reopens the installed database when its file has been rewritten. */
  private fun reopenInstalledDatabaseIfRewritten() {
    if (activeDatabasePath != databaseFile.absolutePath) return

    val installedTimestamp = timestampOf(databaseFile)
    val installedSize = sizeOf(databaseFile)
    if (installedTimestamp < 0) return
    if (installedTimestamp == databaseTimestamp && installedSize == databaseSize) return
    if (installedTimestamp == failedInstalledSwapTimestamp &&
        installedSize == failedInstalledSwapSize) {
      return
    }

    databaseLock.write {
      if (installedTimestamp == failedInstalledSwapTimestamp &&
          installedSize == failedInstalledSwapSize) {
        return@write
      }

      try {
        switchToDatabase(databaseFile.absolutePath, installedTimestamp, installedSize)
        failedInstalledSwapTimestamp = -1
        failedInstalledSwapSize = -1
        log.info("Installed database '{}' was rewritten in place; reopened it.", databaseFile)
      } catch (e: Exception) {
        // Typically an installer still streaming into the file. The timestamp moves again when it
        // finishes, which is what retries this.
        failedInstalledSwapTimestamp = installedTimestamp
        failedInstalledSwapSize = installedSize
        log.error(
            "Cannot reopen the rewritten installed database '{}'; ignoring it until it changes.",
            databaseFile,
            e,
        )
      }
    }
  }

  /**
   * Opens [path] as the active database and refreshes state associated with the active file.
   *
   * The replacement database is opened before the previous database is closed, so a failed open
   * preserves the existing active database.
   */
  private fun switchToDatabase(
      path: String,
      timestamp: Long,
      size: Long,
  ) {
    // Belt and braces for close()'s terminality: every caller holds the write lock, as does
    // close(), so this check cannot race the close it guards against.
    check(!closed) { "documentation content source for '$databaseFile' is closed" }

    val opened = SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY)
    val previous = database

    database = opened
    activeDatabasePath = path
    databaseTimestamp = timestamp
    databaseSize = size
    codec = null
    codecStale = true
    templatesCompressed = null
    clearTemplateCache()
    generation++

    try {
      previous?.close()
    } catch (e: Exception) {
      log.error("Cannot close previous database", e)
    }
  }

  private fun timestampOf(file: File): Long = if (file.isFile) file.lastModified() else -1

  private fun sizeOf(file: File): Long = if (file.isFile) file.length() else -1

  companion object {
    const val CONTENT_CHUNK_SIZE = 1024 * 1024

    // Bounds a render whose output grows without end, which would otherwise raise OutOfMemoryError.
    private const val MAX_RENDERED_CHARS = 4 * 1024 * 1024

    private const val CONTENT_QUERY = """
      SELECT C.content, CT.value, CT.compression, C.templateId
      FROM   Content C, ContentTypes CT
      WHERE  C.contentTypeID = CT.id
      AND    C.path = ?
    """

    private const val CHUNK_QUERY = "SELECT content FROM Content WHERE path = ?"

    private fun chunksAsStream(chunks: List<ByteArray>): InputStream =
        SequenceInputStream(
            Collections.enumeration(chunks.map { ByteArrayInputStream(it) }))

    private fun joinChunks(chunks: List<ByteArray>): ByteArray {
      if (chunks.size == 1) return chunks[0]
      val joined = ByteArray(chunks.sumOf { it.size })
      var offset = 0
      for (chunk in chunks) {
        chunk.copyInto(joined, offset)
        offset += chunk.size
      }
      return joined
    }
  }
}
