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
 * Turns a stored `ContentTypes.value` into the `Content-Type` a client should be sent.
 *
 * <p>Ported from CodeOnTheGo `utils/ContentTypeHeaders.kt` (GPL-3.0). The single place that turns
 * a stored MIME type into a header value, so the in-process interceptor and the local WebServer
 * cannot describe the same row differently.
 *
 * `documentation.db` stores bare MIME types -- no `ContentTypes.value` carries a charset -- so a
 * text response says nothing about its encoding, and a client that does not assume UTF-8 falls
 * back to a legacy single-byte encoding, rendering non-ASCII text as mojibake.
 */
object ContentTypeHeaders {
  private const val UTF_8 = "utf-8"
  private const val TEXT_PLAIN = "text/plain"

  // What a value carrying a control character becomes: renders nothing, injects nothing.
  private const val OCTET_STREAM = "application/octet-stream"

  // Textual types outside text/* and the +xml family.
  private val TEXTUAL_APPLICATION_TYPES =
      setOf(
          "application/javascript",
          "application/ecmascript",
          "application/x-typescript",
          "application/x-sh",
      )

  /**
   * The charset to send with [mimeType], or null when there is none to send: the type is binary,
   * or the format fixes its own encoding.
   *
   * `application/json` is deliberately absent: RFC 8259 defines no charset parameter for it and
   * fixes the encoding as UTF-8, so declaring one is meaningless rather than helpful.
   */
  @JvmStatic
  fun charsetFor(mimeType: String): String? = typeAndCharset(mimeType).second

  /**
   * The media type and the charset to send with it, which is what
   * `WebResourceResponse(type, encoding, stream)` wants and what [headerValue] builds its header
   * from. One decision, so the two documentation transports cannot disagree.
   *
   * The type is normalized, not passed through: the database stores a bare `text` and a
   * `text/text`, neither of which is a media type (`type "/" subtype` is required), and a client
   * that cannot parse the type discards the charset with it. A value carrying a control character
   * is refused outright; see [safeType].
   *
   * An unusable `charset=` counts as declaring nothing, so the default applies.
   */
  @JvmStatic
  fun typeAndCharset(mimeType: String): Pair<String, String?> {
    // Refusal has to be asked, not inferred: a control character inside the charset parameter
    // could otherwise slip through and split the response.
    if (isUntrustworthy(mimeType)) {
      return OCTET_STREAM to null
    }
    val type = safeType(mimeType)
    return type to (declaredCharset(mimeType) ?: defaultCharsetFor(type))
  }

  /**
   * Whether the stored value cannot be trusted into a header at all.
   *
   * A control character anywhere in it -- type, parameter name, or parameter value -- means the
   * whole string is refused rather than repaired. `ContentTypes.value` comes from a database a
   * debug build swaps in from shared storage, and `WebServer` writes the result straight out.
   */
  private fun isUntrustworthy(mimeType: String): Boolean = mimeType.any { it.isISOControl() }

  /** [mimeType]'s media type, normalized and safe to put in a header. */
  private fun safeType(mimeType: String): String {
    // The *whole* stored value, not just the segment before the first ';': a control character in
    // a parameter would otherwise pass and be written into the header by the parameter loop.
    if (mimeType.any { it.isISOControl() }) {
      return OCTET_STREAM
    }
    val type = mimeType.substringBefore(';').trim()
    if (type.isEmpty()) {
      return OCTET_STREAM
    }
    // "text" and "text/text" are the database's own spellings for plain text, and neither parses
    // as a media type.
    return if (type.equals("text", ignoreCase = true) ||
        type.equals("text/text", ignoreCase = true)) {
      TEXT_PLAIN
    } else {
      type
    }
  }

  private fun defaultCharsetFor(safeType: String): String? {
    val type = safeType.lowercase()
    return when {
      // Matched at the boundary: "textual/example" is not a text type.
      type.startsWith("text/") -> UTF_8

      type.endsWith("+xml") || type == "application/xml" -> UTF_8

      // Textual application/* types share no syntactic marker, hence a list. application/json is
      // deliberately absent (see the class KDoc).
      type in TEXTUAL_APPLICATION_TYPES -> UTF_8

      else -> null
    }
  }

  /**
   * The charset [mimeType] already declares, or null when it declares none that is usable.
   *
   * Parsed rather than substring-matched: "charset=" occurs inside other parameters' values, and
   * splitting naively on ';' still finds it when the value itself contains a semicolon.
   */
  private fun declaredCharset(mimeType: String): String? =
      parameters(mimeType)
          .firstOrNull { (name, value) ->
            name.equals("charset", ignoreCase = true) && !value.isNullOrEmpty()
          }
          ?.second

  /** [mimeType]'s `name=value` parameters, with semicolons inside quoted values left alone. */
  private fun parameters(mimeType: String): List<Pair<String, String?>> {
    val found = mutableListOf<Pair<String, String?>>()
    val token = StringBuilder()
    var quoted = false

    // RFC 9110 quoted-pair: inside a quoted string a backslash escapes the next character.
    var escaped = false

    fun take() {
      val text = token.toString().trim()
      token.setLength(0)
      if (text.isEmpty()) return
      val name = text.substringBefore('=').trim()
      val value = if (text.contains('=')) text.substringAfter('=').trim().trim('"') else null
      found += name to value
    }

    var index = mimeType.indexOf(';')
    if (index < 0) return found
    while (++index < mimeType.length) {
      val character = mimeType[index]
      when {
        escaped -> {
          escaped = false
          token.append(character)
        }

        quoted && character == '\\' -> {
          escaped = true
          token.append(character)
        }

        character == '"' -> {
          quoted = !quoted
          token.append(character)
        }

        character == ';' && !quoted -> {
          take()
        }

        else -> {
          token.append(character)
        }
      }
    }
    take()
    return found
  }

  /**
   * The `Content-Type` header value for a row stored as [mimeType].
   *
   * Rebuilt from the parsed parts rather than appended to: emits one normalized type, the other
   * parameters as they were, and exactly one charset -- the same one [typeAndCharset] hands the
   * other transport.
   */
  @JvmStatic
  fun headerValue(mimeType: String): String {
    // Nothing from a refused value is re-emitted: its parameters are exactly where the control
    // characters would have been.
    if (isUntrustworthy(mimeType)) {
      return OCTET_STREAM
    }
    val (type, charset) = typeAndCharset(mimeType)
    return buildString {
      append(type)
      for ((name, value) in parameters(mimeType)) {
        if (name.equals("charset", ignoreCase = true)) continue
        append("; ").append(name)
        if (value != null) append('=').append(quoteIfNeeded(value))
      }
      if (charset != null) append("; charset=").append(quoteIfNeeded(charset))
    }
  }

  /**
   * Re-quotes a parameter value that needed quoting in the first place. [parameters] strips the
   * quotes it parsed, so a value containing a space or a separator has to get them back or the
   * rebuilt header means something different from the stored one.
   */
  private fun quoteIfNeeded(value: String): String =
      if (value.isNotEmpty() &&
          value.none { it.isWhitespace() || it in "\"(),/:;<=>?@[\\]{}" }) {
        value
      } else {
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
      }

  /** Infers a MIME type from a path's extension when a stored type is unavailable. */
  @JvmStatic
  fun forPath(path: String): String =
      when (path.substringAfterLast('.', "").lowercase()) {
        "html", "htm" -> "text/html"
        "css" -> "text/css"
        "js", "mjs" -> "application/javascript"
        "json" -> "application/json"
        "txt", "md" -> "text/plain"
        "xml" -> "application/xml"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "woff2" -> "font/woff2"
        "pdf" -> "application/pdf"
        else -> OCTET_STREAM
      }
}
