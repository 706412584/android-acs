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

package com.tom.rv2ide.documentation.utils

import android.database.sqlite.SQLiteDatabase
import com.aayushatharva.brotli4j.Brotli4jLoader
import com.aayushatharva.brotli4j.decoder.BrotliInputStream
import com.aayushatharva.brotli4j.encoder.BrotliOutputStream
import com.aayushatharva.brotli4j.encoder.Encoder
import com.aayushatharva.brotli4j.encoder.PreparedDictionary
import com.aayushatharva.brotli4j.encoder.PreparedDictionaryGenerator
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("DocumentationCompression")

// brotli4j's PreparedDictionaryGenerator rejects a shorter dictionary with "src is too short"
// (measured: 7 bytes throws, 8 round-trips). The decoder has no such floor.
private const val MIN_DICTIONARY_BYTES = 8

/**
 * Copies [bytes] into a direct [ByteBuffer] -- brotli4j's `attachDictionary` requires a direct
 * buffer and reads the whole capacity.
 *
 * <p>Ported from CodeOnTheGo `utils/DocumentationCompression.kt` (GPL-3.0).
 */
fun toDirectByteBuffer(bytes: ByteArray): ByteBuffer =
    ByteBuffer.allocateDirect(bytes.size).apply {
      put(bytes)
      flip()
    }

/**
 * Loads the shared Brotli dictionary every `compression = 'brotli'` Content row in [db] is
 * compressed against. Returns null (logged) when the database definitively has no dictionary.
 *
 * Deliberately does not catch exceptions itself: an unexpected failure is likely transient, and
 * callers must be able to tell that apart from a definitive absence.
 */
fun loadCompressionDictionary(db: SQLiteDatabase): ByteBuffer? {
  val majorVersion = DatabaseVersionResolver.resolveMajorVersion(db)
  if (majorVersion == null ||
      majorVersion < DatabaseVersionResolver.MAJOR_VERSION_WITH_COMPRESSION_DICTIONARY) {
    log.warn(
        "Database declares documentation version {}, below {}; brotli content is handled without a dictionary.",
        majorVersion ?: "none",
        DatabaseVersionResolver.MAJOR_VERSION_WITH_COMPRESSION_DICTIONARY)
    return null
  }

  val tableExists =
      db.rawQuery(
              "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'CompressionDictionary'",
              null)
          .use { it.moveToFirst() }
  if (!tableExists) {
    log.warn("CompressionDictionary table not found; brotli content is handled without a dictionary.")
    return null
  }

  return db.rawQuery("SELECT data FROM CompressionDictionary WHERE id = 1", null).use { cursor ->
    if (!cursor.moveToFirst()) {
      log.warn("CompressionDictionary table is empty; brotli content is handled without a dictionary.")
      return null
    }
    val bytes = cursor.getBlob(0)
    if (bytes == null) {
      log.warn("CompressionDictionary row has a NULL data column; brotli content is handled without a dictionary.")
      return null
    }
    if (bytes.size < MIN_DICTIONARY_BYTES) {
      log.warn(
          "CompressionDictionary row holds {} bytes, below the {} the encoder requires; brotli content is handled without a dictionary.",
          bytes.size,
          MIN_DICTIONARY_BYTES)
      return null
    }
    toDirectByteBuffer(bytes)
  }
}

/** Whether [db] declares a version whose brotli `Content` rows are dictionary-compressed. */
fun expectsCompressionDictionary(db: SQLiteDatabase): Boolean {
  val majorVersion = DatabaseVersionResolver.resolveMajorVersion(db)
  return majorVersion != null &&
      majorVersion >= DatabaseVersionResolver.MAJOR_VERSION_WITH_COMPRESSION_DICTIONARY
}

/** Whether [db] declares a version whose `Templates` rows are Brotli-compressed. */
fun expectsCompressedTemplates(db: SQLiteDatabase): Boolean {
  val majorVersion = DatabaseVersionResolver.resolveMajorVersion(db)
  return majorVersion != null &&
      majorVersion >= DatabaseVersionResolver.MAJOR_VERSION_WITH_COMPRESSED_TEMPLATES
}

/**
 * Compresses and decompresses documentation `Content` blobs against [dictionary], the shared
 * Brotli dictionary from the database those blobs live in. A null [dictionary] means plain,
 * dictionary-free brotli.
 */
class BrotliDictionaryCodec(
    private val dictionary: ByteBuffer?,
) {
  init {
    require(dictionary == null || dictionary.isDirect) {
      "dictionary must be a direct ByteBuffer (see toDirectByteBuffer)"
    }
    require(dictionary == null || dictionary.capacity() >= MIN_DICTIONARY_BYTES) {
      "dictionary must be at least $MIN_DICTIONARY_BYTES bytes, was ${dictionary?.capacity()}"
    }
  }

  private val preparedDictionary: PreparedDictionary? by lazy {
    dictionary?.let { PreparedDictionaryGenerator.generate(it.duplicate()) }
  }

  /** Builds the encoder's prepared dictionary now rather than on the first [compress]. */
  fun warmUp() {
    ensureBrotliNativeAvailable()
    preparedDictionary
  }

  /** Compresses [input] at the quality and window size the offline documentation pipeline uses. */
  fun compress(input: ByteArray): ByteArray {
    ensureBrotliNativeAvailable()
    val out = ByteArrayOutputStream(input.size)
    BrotliOutputStream(out, encoderParameters).use { stream ->
      preparedDictionary?.let { stream.attachDictionary(it) }
      stream.write(input)
    }
    return out.toByteArray()
  }

  /**
   * Decompresses a `Content` blob read from the same database [dictionary] came from.
   *
   * Takes ownership of [input] and closes it, including when the decoder fails to start.
   */
  fun decompress(input: InputStream): ByteArray {
    ensureBrotliNativeAvailable()
    val stream =
        try {
          BrotliInputStream(input)
        } catch (e: Throwable) {
          input.close()
          throw e
        }
    return stream.use {
      dictionary?.let { dict -> it.attachDictionary(dict) }
      it.readBytes()
    }
  }

  companion object {
    // Matches OfflineDocumentationTools' encode settings.
    private val encoderParameters: Encoder.Parameters by lazy {
      Encoder.Parameters().setQuality(11).setWindow(24)
    }
  }
}

/**
 * Loads brotli4j's native library if nothing else has yet, and turns its absence into a failed
 * request rather than a dead app (`UnsatisfiedLinkError` is an Error, not an Exception).
 */
private fun ensureBrotliNativeAvailable() {
  try {
    Brotli4jLoader.ensureAvailability()
  } catch (e: UnsatisfiedLinkError) {
    throw IOException(
        "brotli4j's native library is unavailable, so brotli content cannot be handled", e)
  }
}

/**
 * Decompresses a plain, dictionary-free Brotli stream, such as the outer `documentation.db.br`
 * release package produced by `tools/docdb/pack.py`. The shared dictionary applies only to
 * `Content`/`Templates` rows inside the database, not to this wrapper.
 */
fun decompressPlainBrotli(input: InputStream, output: OutputStream) {
  ensureBrotliNativeAvailable()
  BrotliInputStream(input).use { stream -> stream.copyTo(output) }
}
