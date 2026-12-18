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
import io.pebbletemplates.pebble.error.LoaderException
import io.pebbletemplates.pebble.loader.Loader
import java.io.Reader
import java.io.StringReader
import org.slf4j.LoggerFactory

/**
 * Resolves Pebble template names against the `Templates` table, so a template can pull in another
 * one with `extends`, `include`, `import` or `embed`.
 *
 * <p>Ported from CodeOnTheGo `documentation/DatabaseTemplateLoader.kt` (GPL-3.0).
 *
 * Names are `Templates.name` values, matched exactly: the table is a flat namespace.
 *
 * @param database Supplies the database to read, or null when none is open. Called on every
 *   resolution because the source swaps the handle when a newer database appears.
 * @param decode Turns a row's stored bytes into the template's UTF-8 text (Brotli on v3).
 */
internal class DatabaseTemplateLoader(
    private val database: () -> SQLiteDatabase?,
    private val decode: (SQLiteDatabase, ByteArray) -> ByteArray,
) : Loader<String> {
  override fun getReader(name: String): Reader {
    val database =
        database()
            ?: throw LoaderException(null, "No documentation database is open, for template '$name'")

    val body =
        try {
          database.rawQuery(TEMPLATE_QUERY, arrayOf(name)).use { cursor ->
            when {
              cursor.count > 1 -> {
                throw LoaderException(null, "Template '$name' is shared by more than one database row")
              }

              !cursor.moveToFirst() -> {
                throw LoaderException(null, "Template '$name' not found in the database")
              }

              else -> {
                cursor.getBlob(0) ?: throw LoaderException(null, "Template '$name' has no body")
              }
            }
          }
        } catch (e: LoaderException) {
          throw e
        } catch (e: RuntimeException) {
          throw LoaderException(e, "Cannot read template '$name' from the database")
        }

    val text =
        try {
          decode(database, body)
        } catch (e: Exception) {
          log.error(
              "Template '{}' in '{}' does not decode; the page using it fails",
              name,
              database.path,
              e)
          throw LoaderException(e, "Cannot decode template '$name'")
        }

    return StringReader(text.toString(Charsets.UTF_8))
  }

  override fun resourceExists(name: String): Boolean {
    val database = database() ?: return false
    return try {
      database.rawQuery(COUNT_QUERY, arrayOf(name)).use { cursor ->
        cursor.moveToFirst() && cursor.getInt(0) == 1
      }
    } catch (e: RuntimeException) {
      log.warn("Cannot look up template '{}' in the database", name, e)
      false
    }
  }

  override fun createCacheKey(name: String): String = name

  override fun resolveRelativePath(
      relativePath: String,
      anchorPath: String,
  ): String = relativePath

  override fun setCharset(charset: String) = Unit

  override fun setPrefix(prefix: String) = Unit

  override fun setSuffix(suffix: String) = Unit

  private companion object {
    private val log = LoggerFactory.getLogger(DatabaseTemplateLoader::class.java)

    private const val TEMPLATE_QUERY = "SELECT content FROM Templates WHERE name = ?"

    private const val COUNT_QUERY = "SELECT COUNT(*) FROM Templates WHERE name = ?"
  }
}
