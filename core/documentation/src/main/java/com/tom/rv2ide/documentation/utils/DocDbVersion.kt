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

/**
 * Semver of `documentation.db` (`DocumentationDatabaseVersion` table), plus the format rules
 * the app gates on:
 *
 * - `major >= 2`: brotli `Content` rows are compressed against `CompressionDictionary`.
 * - `major >= 3`: tooltip tables are the keyed v3 shape and every `Templates` row is compressed.
 *
 * <p>Ported from CodeOnTheGo's documentation database contract (see 04 专题 §4.3.2).
 */
data class DocDbVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
) : Comparable<DocDbVersion> {

  override fun compareTo(other: DocDbVersion): Int =
      compareValuesBy(this, other, DocDbVersion::major, DocDbVersion::minor, DocDbVersion::patch)

  fun isSupported(maxSupportedMajor: Int = MAX_SUPPORTED_MAJOR): Boolean =
      major in 1..maxSupportedMajor

  fun expectsCompressionDictionary(): Boolean =
      major >= MAJOR_VERSION_WITH_COMPRESSION_DICTIONARY

  fun expectsKeyedTooltips(): Boolean = major >= MAJOR_VERSION_WITH_KEYED_TOOLTIPS

  fun expectsCompressedTemplates(): Boolean = major >= MAJOR_VERSION_WITH_COMPRESSED_TEMPLATES

  override fun toString(): String = "$major.$minor.$patch"

  companion object {
    const val MAJOR_VERSION_WITH_COMPRESSION_DICTIONARY = 2
    const val MAJOR_VERSION_WITH_KEYED_TOOLTIPS = 3
    const val MAJOR_VERSION_WITH_COMPRESSED_TEMPLATES = 3
    const val MAX_SUPPORTED_MAJOR = 3

    /** Parses "3.0.0"; returns null on malformed input. */
    @JvmStatic
    fun parseOrNull(value: String?): DocDbVersion? {
      val parts = value?.trim()?.split('.') ?: return null
      if (parts.size != 3) return null
      val numbers = parts.map { it.toIntOrNull() ?: return null }
      if (numbers.any { it < 0 }) return null
      return DocDbVersion(numbers[0], numbers[1], numbers[2])
    }
  }
}
