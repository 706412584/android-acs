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
import org.slf4j.LoggerFactory

/**
 * Reads the `documentation.db` version metadata (ported from CodeOnTheGo
 * `utils/DatabaseVersionResolver.kt`, GPL-3.0).
 */
object DatabaseVersionResolver {

  const val VERSION_UNKNOWN = "Version Unknown"

  private val log = LoggerFactory.getLogger(DatabaseVersionResolver::class.java)

  private const val QUERY_WHOLEDB = """
    SELECT changeTime, who
    FROM   LastChange
    WHERE  documentationSet = 'wholedb'
    LIMIT  1
  """

  /** From this MAJOR on, brotli `Content` rows use `CompressionDictionary`. */
  const val MAJOR_VERSION_WITH_COMPRESSION_DICTIONARY = 2

  /** From this MAJOR on, Tooltips is the keyed v3 shape and `Templates` rows are compressed. */
  const val MAJOR_VERSION_WITH_KEYED_TOOLTIPS = 3

  /** From this MAJOR on, every `Templates` row is Brotli-compressed. */
  const val MAJOR_VERSION_WITH_COMPRESSED_TEMPLATES = 3

  private const val QUERY_VERSION_TABLE_EXISTS = """
    SELECT 1
    FROM   sqlite_master
    WHERE  type = 'table' AND name = 'DocumentationDatabaseVersion'
  """

  // One row by contract; the ORDER BY defends a file that breaks it, and MAX(major) is the
  // tempting wrong answer -- a rebuild from an older content set has to read as a downgrade.
  private const val QUERY_MAJOR_VERSION = """
    SELECT major, (SELECT COUNT(*) FROM DocumentationDatabaseVersion)
    FROM   DocumentationDatabaseVersion
    ORDER BY changeTime DESC, rowid DESC
    LIMIT  1
  """

  private const val QUERY_FALLBACK_LATEST = """
    SELECT changeTime, documentationSet, who
    FROM   LastChange
    ORDER BY changeTime DESC
    LIMIT  1
  """

  /** Resolves the database version from the available change history, or [VERSION_UNKNOWN]. */
  @JvmStatic
  fun resolveDatabaseVersion(db: SQLiteDatabase): String {
    return try {
      db.rawQuery(QUERY_WHOLEDB, arrayOf()).use { c ->
        if (c.moveToFirst()) {
          return formatVersion(changeTime = c.getString(0), who = c.getString(1))
        }
      }

      db.rawQuery(QUERY_FALLBACK_LATEST, arrayOf()).use { c ->
        if (c.moveToFirst()) {
          val result =
              formatVersion(
                  changeTime = c.getString(0),
                  who = c.getString(2),
                  documentationSet = c.getString(1),
              )
          log.error("Missing 'wholedb' record in LastChange table; falling back to {}", result)
          return result
        }
      }

      log.error("No versioning information available")
      VERSION_UNKNOWN
    } catch (e: Exception) {
      log.error("No versioning information available", e)
      VERSION_UNKNOWN
    }
  }

  /**
   * The MAJOR version [db] declares in `DocumentationDatabaseVersion`, or null when that table is
   * absent, empty, or holds a NULL major.
   *
   * Deliberately does *not* catch exceptions, unlike [resolveDatabaseVersion]: callers cache the
   * answer for the lifetime of a database, so a transient `SQLiteException` has to stay
   * distinguishable from a definitive "no version table".
   */
  @JvmStatic
  fun resolveMajorVersion(db: SQLiteDatabase): Int? {
    val tableExists =
        db.rawQuery(QUERY_VERSION_TABLE_EXISTS, arrayOf()).use { it.moveToFirst() }
    if (!tableExists) {
      return null
    }
    return db.rawQuery(QUERY_MAJOR_VERSION, arrayOf()).use { cursor ->
      if (!cursor.moveToFirst()) {
        return@use null
      }
      val rows = cursor.getInt(1)
      if (rows > 1) {
        log.warn(
            "DocumentationDatabaseVersion holds {} rows; it is meant to hold one. Using the row written last; the database was built by something that appended instead of replacing.",
            rows,
        )
      }
      if (cursor.isNull(0)) {
        log.warn(
            "DocumentationDatabaseVersion's newest row has a NULL major; treating the database as declaring no version, which disables dictionary decoding.",
        )
        null
      } else {
        cursor.getInt(0)
      }
    }
  }

  /**
   * Throws [IllegalStateException] unless [db] declares at least
   * [MAJOR_VERSION_WITH_KEYED_TOOLTIPS], naming the version it does declare. Tooltip readers and
   * writers call it first, so a database with the earlier tooltip tables fails with that reason
   * rather than on a missing table or column partway through.
   */
  @JvmStatic
  fun requireKeyedTooltips(db: SQLiteDatabase) {
    val major = resolveMajorVersion(db)
    check(major != null && major >= MAJOR_VERSION_WITH_KEYED_TOOLTIPS) {
      "documentation.db declares documentation version ${major ?: "none"}; its tooltip tables need " +
          "$MAJOR_VERSION_WITH_KEYED_TOOLTIPS or later"
    }
  }

  private fun formatVersion(
      changeTime: String?,
      who: String?,
      documentationSet: String? = null,
  ): String {
    val parts = mutableListOf<String>()
    if (!changeTime.isNullOrBlank()) parts += changeTime
    if (!documentationSet.isNullOrBlank()) parts += "($documentationSet)"
    if (!who.isNullOrBlank()) parts += who
    return parts.joinToString(separator = " ").ifEmpty { VERSION_UNKNOWN }
  }
}
