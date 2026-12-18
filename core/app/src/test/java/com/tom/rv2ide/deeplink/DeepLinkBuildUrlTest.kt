/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.deeplink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [DeepLinkRequest.buildUrl] 写侧测试：通过 [DeepLinkRequest.parseUrl] 往返校验。
 */
class DeepLinkBuildUrlTest {
  private fun roundTrip(url: String?) = DeepLinkRequest.parseUrl(url)

  @Test
  fun `project only`() {
    val url = DeepLinkRequest.buildUrl(projectName = "MyApp")
    assertEquals("https://android-acs.dev/device/open/project/MyApp", url)
    assertEquals(DeepLinkRequest(projectName = "MyApp"), roundTrip(url))
  }

  @Test
  fun `file with line and column`() {
    val url = DeepLinkRequest.buildUrl("MyApp", "src/main/Main.kt", line = 7, column = 3)
    assertEquals(
        "https://android-acs.dev/device/open/project/MyApp/file/src/main/Main.kt/line/7/column/3",
        url)
    assertEquals(
        DeepLinkRequest(
            projectName = "MyApp",
            fileRequest =
                PendingFileRequest(filePath = "src/main/Main.kt", lineRaw = "7", columnRaw = "3"),
        ),
        roundTrip(url))
  }

  @Test
  fun `path separators stay separators, they are not percent-encoded away`() {
    val url = DeepLinkRequest.buildUrl("MyApp", "src/main/Main.kt")!!
    assertFalse(url.contains("%2F"))
    assertTrue(url.endsWith("/file/src/main/Main.kt"))
  }

  @Test
  fun `space in project name is encoded and survives the round trip`() {
    val url = DeepLinkRequest.buildUrl("My App", "Main.kt", line = 1, column = 1)!!
    assertTrue(url.contains("/project/My%20App/"))
    assertEquals("My App", roundTrip(url)?.projectName)
  }

  @Test
  fun `hash in a filename is encoded rather than truncating the path into a fragment`() {
    val url = DeepLinkRequest.buildUrl("MyApp", "notes/Draft#1.md", line = 4, column = 2)!!
    assertTrue(url.contains("Draft%231.md"))
    assertEquals("notes/Draft#1.md", roundTrip(url)?.fileRequest?.filePath)
  }

  @Test
  fun `question mark in a filename is encoded rather than starting a query`() {
    val url = DeepLinkRequest.buildUrl("MyApp", "Why?.txt")!!
    assertTrue(url.contains("Why%3F.txt"))
    assertEquals("Why?.txt", roundTrip(url)?.fileRequest?.filePath)
  }

  @Test
  fun `decomposed accented name survives the round trip byte for byte`() {
    val nfd = "Cafe\u0301"
    val url = DeepLinkRequest.buildUrl(nfd, "Main.kt")!!
    assertTrue(url.contains("Cafe%CC%81"))
    assertEquals(nfd, roundTrip(url)?.projectName)
  }

  @Test
  fun `a directory named line does not swallow the file path when line and column are written`() {
    val url = DeepLinkRequest.buildUrl("MyApp", "src/line/5", line = 7, column = 3)!!
    assertEquals(
        DeepLinkRequest(
            projectName = "MyApp",
            fileRequest =
                PendingFileRequest(filePath = "src/line/5", lineRaw = "7", columnRaw = "3"),
        ),
        roundTrip(url))
  }

  @Test
  fun `refuses the same path with no line, because parse would read it as metadata`() {
    assertNull(DeepLinkRequest.buildUrl("MyApp", "src/line/5"))
    assertNull(DeepLinkRequest.buildUrl("MyApp", "src/column/5"))
    assertNotNull(DeepLinkRequest.buildUrl("MyApp", "src/line/5", line = 7, column = 3))
  }

  @Test
  fun `the shared project-name rule is exactly what buildUrl enforces`() {
    for (name in listOf("MyApp", "My App", "Cafe\u0301", "we ird-name_1")) {
      assertTrue(DeepLinkRequest.isLinkableProjectName(name))
      assertNotNull(DeepLinkRequest.buildUrl(name))
    }
    for (name in listOf("", ".", "..", ".hidden", "nested/MyApp", "nested\\MyApp")) {
      assertFalse(DeepLinkRequest.isLinkableProjectName(name))
      assertNull(DeepLinkRequest.buildUrl(name))
    }
  }

  @Test
  fun `rejects dot segments the reader would refuse or an intermediary would rewrite`() {
    assertNull(DeepLinkRequest.buildUrl("."))
    assertNull(DeepLinkRequest.buildUrl(".."))
    assertNull(DeepLinkRequest.buildUrl(".hidden"))

    assertNull(DeepLinkRequest.buildUrl("MyApp", "../../etc/passwd"))
    assertNull(DeepLinkRequest.buildUrl("MyApp", "src/./Main.kt"))

    assertNotNull(DeepLinkRequest.buildUrl("MyApp", ".gitignore", line = 1, column = 1))
  }

  @Test
  fun `never returns a url that parses back as something else`() {
    val cases =
        listOf(
            Triple("MyApp", "src/main/Main.kt", 7 to 3),
            Triple("My App", "a b/c d.kt", 1 to 1),
            Triple("Cafe\u0301", "notes/Draft#1.md", 12 to 40),
            Triple("MyApp", "src/line/5", 7 to 3),
            Triple("MyApp", "src/column/9/line/2", 4 to 6),
        )
    for ((project, path, coords) in cases) {
      val (line, column) = coords
      val url = DeepLinkRequest.buildUrl(project, path, line, column)
      assertNotNull(url)
      assertEquals(
          DeepLinkRequest(
              projectName = project,
              fileRequest =
                  PendingFileRequest(
                      filePath = path,
                      lineRaw = line.toString(),
                      columnRaw = column.toString(),
                  ),
          ),
          roundTrip(url))
    }
  }

  @Test
  fun `refuses a column with no line, which the reader would silently apply to line 1`() {
    assertNull(DeepLinkRequest.buildUrl("MyApp", "Main.kt", line = null, column = 3))
  }

  @Test
  fun `refuses paths the reader rejects lexically, not just the ones with slash components`() {
    assertNull(DeepLinkRequest.buildUrl("MyApp", "a\\..\\b.kt", line = 1, column = 1))
    assertNull(DeepLinkRequest.buildUrl("MyApp", "\\Main.kt", line = 1, column = 1))
    assertNull(DeepLinkRequest.buildUrl("MyApp", "/Main.kt", line = 1, column = 1))
    assertNull(DeepLinkRequest.buildUrl("MyApp", "a\u0000b.kt", line = 1, column = 1))

    assertNotNull(DeepLinkRequest.buildUrl("MyApp", "we\\ird.kt", line = 1, column = 1))
  }

  @Test
  fun `rejects a project name that cannot name a direct child of the projects root`() {
    assertNull(DeepLinkRequest.buildUrl(""))
    assertNull(DeepLinkRequest.buildUrl("nested/MyApp"))
    assertNull(DeepLinkRequest.buildUrl("nested\\MyApp"))
  }

  @Test
  fun `rejects an empty path component, which would emit a rejected double slash`() {
    assertNull(DeepLinkRequest.buildUrl("MyApp", "src//Main.kt"))
    assertNull(DeepLinkRequest.buildUrl("MyApp", "/Main.kt"))
    assertNull(DeepLinkRequest.buildUrl("MyApp", ""))
  }

  @Test
  fun `rejects a line or column that parse would report back as invalid`() {
    assertNull(DeepLinkRequest.buildUrl("MyApp", "Main.kt", line = 0))
    assertNull(DeepLinkRequest.buildUrl("MyApp", "Main.kt", line = -1))
    assertNull(DeepLinkRequest.buildUrl("MyApp", "Main.kt", line = 1, column = 0))
  }

  @Test
  fun `rejects a line with no file to apply it to`() {
    assertNull(DeepLinkRequest.buildUrl("MyApp", filePath = null, line = 7))
  }

  @Test
  fun `the length ceiling falls exactly on 512 decoded characters`() {
    val prefixLength = "/device/open/project/P/file/".length
    assertEquals(28, prefixLength)

    assertNotNull(DeepLinkRequest.buildUrl("P", "a".repeat(512 - prefixLength)))
    assertNull(DeepLinkRequest.buildUrl("P", "a".repeat(513 - prefixLength)))
    assertNull(DeepLinkRequest.buildUrl("P", "a".repeat(600)))
  }

  @Test
  fun `a wildcard is never written, whatever the arguments`() {
    assertNull(DeepLinkRequest.buildUrl(DeepLinkRequest.WILDCARD_PROJECT))
    assertNull(DeepLinkRequest.buildUrl(DeepLinkRequest.WILDCARD_PROJECT, "a.kt", 1, 1))
  }

  @Test
  fun `the whole angle-bracket namespace is refused as a project name`() {
    assertNull(DeepLinkRequest.buildUrl("<x>"))
    assertFalse(DeepLinkRequest.isLinkableProjectName("<x>"))
    assertFalse(DeepLinkRequest.isLinkableProjectName("<*>"))
    assertTrue(DeepLinkRequest.isLinkableProjectName("<x"))
    assertTrue(DeepLinkRequest.isLinkableProjectName("x>"))
  }
}
