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

import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Normalization for `Content.path` lookups: stored paths have no leading slash, no `..`
 * segments, and are percent-encoded; request paths are matched raw first with a
 * percent-decoded fallback on a miss (shared by the interceptor and WebServer so both agree on
 * which pages exist).
 */
object DocumentationPaths {

  /** Chunk size for `Content` rows: 1 MiB (continuation rows are `path-1`, `path-2`, ...). */
  const val CHUNK_SIZE = 1024 * 1024

  /**
   * Normalizes a request path into a stored-path candidate: strips query/fragment and leading
   * slashes, collapses duplicate slashes. Returns null for traversal (`..`) or control chars.
   */
  @JvmStatic
  fun normalizeRequestPath(rawPath: String?): String? {
    if (rawPath == null) return null
    var path = rawPath.substringBefore('?').substringBefore('#')
    path = path.replace('\\', '/')
    while (path.startsWith("/")) path = path.substring(1)
    if (path.isEmpty()) return null
    val segments = ArrayList<String>()
    for (segment in path.split('/')) {
      if (segment.isEmpty() || segment == ".") continue
      if (segment == "..") return null
      if (segment.any { it.code < 0x20 }) return null
      segments.add(segment)
    }
    if (segments.isEmpty()) return null
    return segments.joinToString("/")
  }

  /** Percent-decodes a path once; returns null when the encoding is malformed. */
  @JvmStatic
  fun percentDecode(path: String): String? =
      try {
        URLDecoder.decode(path.replace("+", "%2B"), StandardCharsets.UTF_8.name())
      } catch (e: IllegalArgumentException) {
        null
      }

  /** Path of a continuation chunk (`base` for index 0, `base-1`, `base-2`, ...). */
  @JvmStatic
  fun chunkPath(basePath: String, index: Int): String =
      if (index <= 0) basePath else "$basePath-$index"

  /**
   * Extracts the continuation index of [path] relative to [basePath], or -1 when [path] is not
   * a continuation of [basePath]. Used by the content source to reassemble chunks.
   */
  @JvmStatic
  fun chunkIndex(basePath: String, path: String): Int {
    if (path == basePath) return 0
    val prefix = "$basePath-"
    if (!path.startsWith(prefix)) return -1
    val suffix = path.substring(prefix.length)
    if (suffix.isEmpty() || !suffix.all { it.isDigit() }) return -1
    return suffix.toIntOrNull() ?: -1
  }
}
