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

class DocumentationUtilsTest {

  @Test
  fun docDbVersionParsesComparesAndGatesFormats() {
    val v3 = DocDbVersion.parseOrNull("3.0.0")!!
    assertEquals(DocDbVersion(3, 0, 0), v3)
    assertTrue(v3.isSupported())
    assertTrue(v3.expectsCompressionDictionary())
    assertTrue(v3.expectsKeyedTooltips())
    assertTrue(v3.expectsCompressedTemplates())

    val v2 = DocDbVersion(2, 4, 1)
    assertTrue(v2.isSupported())
    assertTrue(v2.expectsCompressionDictionary())
    assertFalse(v2.expectsKeyedTooltips())
    assertFalse(v2.expectsCompressedTemplates())
    assertTrue(v2 < v3)
    assertTrue(DocDbVersion(4, 0, 0).let { !it.isSupported() })

    assertNull(DocDbVersion.parseOrNull("3.0"))
    assertNull(DocDbVersion.parseOrNull("x.y.z"))
    assertNull(DocDbVersion.parseOrNull(null))
  }

  @Test
  fun documentationPathsNormalizeAndChunk() {
    assertEquals("i/index.html", DocumentationPaths.normalizeRequestPath("/i/index.html?x=1#y"))
    assertEquals("i/index.html", DocumentationPaths.normalizeRequestPath("//i//index.html"))
    assertNull(DocumentationPaths.normalizeRequestPath("/i/../secret"))
    assertNull(DocumentationPaths.normalizeRequestPath(""))
    assertNull(DocumentationPaths.normalizeRequestPath(null))

    assertEquals("i/my page.html", DocumentationPaths.percentDecode("i/my%20page.html"))
    assertNull(DocumentationPaths.percentDecode("i/%zz"))

    assertEquals("i/a.html", DocumentationPaths.chunkPath("i/a.html", 0))
    assertEquals("i/a.html-2", DocumentationPaths.chunkPath("i/a.html", 2))
    assertEquals(0, DocumentationPaths.chunkIndex("i/a.html", "i/a.html"))
    assertEquals(3, DocumentationPaths.chunkIndex("i/a.html", "i/a.html-3"))
    assertEquals(-1, DocumentationPaths.chunkIndex("i/a.html", "i/b.html-3"))
    assertEquals(-1, DocumentationPaths.chunkIndex("i/a.html", "i/a.html-x"))
  }
}
