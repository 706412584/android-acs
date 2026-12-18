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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ported from CodeOnTheGo `utils/ContentTypeHeadersTest.kt` (GPL-3.0).
 *
 * Text served without a charset renders as mojibake wherever the client's guess goes wrong. These
 * cover what is actually sent, which is not always what was stored -- the header is rebuilt from
 * the parsed parts so a malformed stored value cannot produce a malformed response.
 */
class ContentTypeHeadersTest {

  @Test
  fun textTypesGetUtf8() {
    for (type in listOf("text/html", "text/css", "text/javascript", "text/markdown")) {
      assertEquals("$type; charset=utf-8", ContentTypeHeaders.headerValue(type))
    }
  }

  @Test
  fun nonMediaTypeSpellingsBecomeTextPlain() {
    assertEquals("text/plain; charset=utf-8", ContentTypeHeaders.headerValue("text"))
    assertEquals("text/plain; charset=utf-8", ContentTypeHeaders.headerValue("text/text"))
    assertEquals("text/plain" to "utf-8", ContentTypeHeaders.typeAndCharset("text"))
  }

  @Test
  fun aTypeCarryingAControlCharacterIsRefusedNotRepaired() {
    val injected = "text/html\r\nContent-Length: 0\r\n\r\nHTTP/1.1 200 OK"

    assertEquals("application/octet-stream", ContentTypeHeaders.headerValue(injected))
    assertEquals("application/octet-stream", ContentTypeHeaders.headerValue("text/html\u0000"))
    assertEquals("application/octet-stream", ContentTypeHeaders.headerValue(""))
  }

  @Test
  fun aControlCharacterInAParameterIsRefusedToo() {
    val injected = "text/html; note=x\r\nX-Injected: y"

    assertEquals("application/octet-stream", ContentTypeHeaders.headerValue(injected))
    assertEquals("application/octet-stream" to null, ContentTypeHeaders.typeAndCharset(injected))
  }

  @Test
  fun binaryTypesAreLeftAlone() {
    for (type in listOf("image/png", "image/gif", "application/pdf", "font/woff2", "video/mp4")) {
      assertNull(ContentTypeHeaders.charsetFor(type))
      assertEquals(type, ContentTypeHeaders.headerValue(type))
    }
  }

  @Test
  fun jsonIsLeftAlone() {
    assertNull(ContentTypeHeaders.charsetFor("application/json"))
    assertEquals("application/json", ContentTypeHeaders.headerValue("application/json"))
  }

  @Test
  fun xmlBasedTypesGetUtf8() {
    assertEquals("image/svg+xml; charset=utf-8", ContentTypeHeaders.headerValue("image/svg+xml"))
    assertEquals("application/xml; charset=utf-8", ContentTypeHeaders.headerValue("application/xml"))
  }

  @Test
  fun anExistingCharsetIsKeptNeverDoubled() {
    assertEquals(
        "text/html; charset=iso-8859-1",
        ContentTypeHeaders.headerValue("text/html; charset=iso-8859-1"))
    assertEquals(
        "text/html; charset=UTF-8", ContentTypeHeaders.headerValue("text/html; CHARSET=UTF-8"))
  }

  @Test
  fun anUnusableCharsetIsReplaced() {
    assertEquals("text/html; charset=utf-8", ContentTypeHeaders.headerValue("text/html; charset="))
    assertEquals("text/html; charset=utf-8", ContentTypeHeaders.headerValue("text/html; charset"))
    assertEquals(
        "text/html; charset=iso-8859-1",
        ContentTypeHeaders.headerValue("text/html; charset=; charset=iso-8859-1"))
  }

  @Test
  fun bothTransportsAgreeOnEveryFormOfUnusableCharset() {
    for (stored in listOf("text/html; charset=", "text/html; charset", "text", "text/html")) {
      val (type, charset) = ContentTypeHeaders.typeAndCharset(stored)
      assertEquals("$type; charset=$charset", ContentTypeHeaders.headerValue(stored))
    }
  }

  @Test
  fun charsetInsideAnotherParametersValueDoesNotCountAsADeclaration() {
    assertEquals(
        """text/html; note="charset=utf-8"; charset=utf-8""",
        ContentTypeHeaders.headerValue("""text/html; note="charset=utf-8""""))
    assertEquals(
        """text/html; note="x; charset=utf-8"; charset=utf-8""",
        ContentTypeHeaders.headerValue("""text/html; note="x; charset=utf-8""""))
  }

  @Test
  fun anEscapedQuoteDoesNotEndAQuotedParameterValue() {
    assertEquals(
        "text/html" to "utf-8",
        ContentTypeHeaders.typeAndCharset("""text/html; note="a\"; charset=iso-8859-1""""))
  }

  @Test
  fun aTypeThatMerelyBeginsWithTextIsNotATextType() {
    assertNull(ContentTypeHeaders.charsetFor("textual/example"))
    assertEquals("textual/example", ContentTypeHeaders.headerValue("textual/example"))
  }

  @Test
  fun casingAndStrayWhitespaceOnTheTypeAreTolerated() {
    assertEquals("TEXT/HTML; charset=utf-8", ContentTypeHeaders.headerValue("TEXT/HTML"))
    assertEquals("text/html; charset=utf-8", ContentTypeHeaders.headerValue("text/html "))
    assertEquals(
        "text/html; boundary=x; charset=utf-8",
        ContentTypeHeaders.headerValue("text/html;boundary=x"))
  }

  @Test
  fun typeAndCharsetSplitsTheTypeFromTheCharsetItShouldDeclare() {
    assertEquals("text/html" to "utf-8", ContentTypeHeaders.typeAndCharset("text/html"))
    assertEquals("image/png" to null, ContentTypeHeaders.typeAndCharset("image/png"))
    assertEquals(
        "text/html" to "iso-8859-1",
        ContentTypeHeaders.typeAndCharset("text/html; charset=iso-8859-1"))
  }

  @Test
  fun aControlCharacterInTheCharsetParameterRefusesTheWholeValue() {
    val split = "text/html; charset=x\r\n\r\n<script>alert(1)</script>"

    val header = ContentTypeHeaders.headerValue(split)

    assertEquals("application/octet-stream", header)
    assertFalse(header.contains("\r"))
    assertFalse(header.contains("\n"))
    assertNull(ContentTypeHeaders.typeAndCharset(split).second)
  }

  @Test
  fun aControlCharacterInAParameterNameRefusesTheWholeValue() {
    assertEquals(
        "application/octet-stream",
        ContentTypeHeaders.headerValue("text/html; x\r\nX-Injected: y=1"))
  }

  @Test
  fun aQuotedCharsetCannotSmuggleASecondParameter() {
    val header = ContentTypeHeaders.headerValue("""text/html; charset="utf-8; x=y"""")

    assertEquals("""text/html; charset="utf-8; x=y"""", header)
  }

  @Test
  fun aStoredOctetStreamKeepsItsOwnParameters() {
    val header = ContentTypeHeaders.headerValue("application/octet-stream; name=file.bin")

    assertTrue(header.contains("name=file.bin"))
  }

  @Test
  fun forPathInfersMimeTypes() {
    assertEquals("text/html", ContentTypeHeaders.forPath("i/index.html"))
    assertEquals("image/png", ContentTypeHeaders.forPath("a/x.png"))
    assertEquals("application/octet-stream", ContentTypeHeaders.forPath("a/x.bin"))
  }
}
