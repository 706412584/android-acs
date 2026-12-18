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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [DeepLinkRequest.parseUrl] 纯 JVM 解析测试（不依赖 Robolectric/`android.net.Uri`）。
 */
class DeepLinkRequestTest {
  private fun parse(url: String?) = DeepLinkRequest.parseUrl(url)

  @Test
  fun `project only`() {
    val request = parse("https://www.android-acs.dev/device/open/project/MyApp")
    assertEquals(DeepLinkRequest(projectName = "MyApp"), request)
  }

  @Test
  fun `project and file`() {
    val request = parse("https://www.android-acs.dev/device/open/project/MyApp/file/Main.kt")
    assertEquals(
        DeepLinkRequest(
            projectName = "MyApp",
            fileRequest = PendingFileRequest(filePath = "Main.kt", lineRaw = null, columnRaw = null),
        ),
        request)
  }

  @Test
  fun `project, file, and line`() {
    val request =
        parse("https://www.android-acs.dev/device/open/project/MyApp/file/Main.kt/line/42")
    assertEquals(
        DeepLinkRequest(
            projectName = "MyApp",
            fileRequest = PendingFileRequest(filePath = "Main.kt", lineRaw = "42", columnRaw = null),
        ),
        request)
  }

  @Test
  fun `project, file, line, and column`() {
    val request =
        parse(
            "https://www.android-acs.dev/device/open/project/MyApp/file/Main.kt/line/42/column/7")
    assertEquals(
        DeepLinkRequest(
            projectName = "MyApp",
            fileRequest = PendingFileRequest(filePath = "Main.kt", lineRaw = "42", columnRaw = "7"),
        ),
        request)
  }

  @Test
  fun `multi-segment file path is rejoined with slashes`() {
    val request =
        parse(
            "https://www.android-acs.dev/device/open/project/MyApp/file/app/src/main/Main.kt/line/1")
    assertEquals("app/src/main/Main.kt", request?.fileRequest?.filePath)
    assertEquals("1", request?.fileRequest?.lineRaw)
  }

  @Test
  fun `project name equal to a reserved keyword does not corrupt line parsing`() {
    val request =
        parse("https://www.android-acs.dev/device/open/project/line/file/Main.kt/line/42")
    assertEquals(
        DeepLinkRequest(
            projectName = "line",
            fileRequest = PendingFileRequest(filePath = "Main.kt", lineRaw = "42", columnRaw = null),
        ),
        request)
  }

  @Test
  fun `project name equal to the file keyword does not corrupt the file lookup`() {
    val request = parse("https://www.android-acs.dev/device/open/project/file/file/Main.kt")
    assertEquals(
        DeepLinkRequest(
            projectName = "file",
            fileRequest = PendingFileRequest(filePath = "Main.kt", lineRaw = null, columnRaw = null),
        ),
        request)
  }

  @Test
  fun `a file path segment literally named 'line' is preserved when a real line suffix follows`() {
    val request =
        parse("https://www.android-acs.dev/device/open/project/MyApp/file/line/Main.kt/line/42")
    assertEquals(
        DeepLinkRequest(
            projectName = "MyApp",
            fileRequest =
                PendingFileRequest(filePath = "line/Main.kt", lineRaw = "42", columnRaw = null),
        ),
        request)
  }

  @Test
  fun `a file path segment literally named 'column' is preserved when a real trailing pair follows`() {
    val request =
        parse(
            "https://www.android-acs.dev/device/open/project/MyApp/file/column/Main.kt/line/1/column/7")
    assertEquals(
        DeepLinkRequest(
            projectName = "MyApp",
            fileRequest =
                PendingFileRequest(filePath = "column/Main.kt", lineRaw = "1", columnRaw = "7"),
        ),
        request)
  }

  @Test
  fun `a file path that is only 'line' plus one segment names no file, so there is no file request`() {
    val request = parse("https://www.android-acs.dev/device/open/project/MyApp/file/line/Main.kt")
    assertEquals(DeepLinkRequest(projectName = "MyApp", fileRequest = null), request)
  }

  @Test
  fun `a numeric line with no file path is a plain project-open link`() {
    assertEquals(
        DeepLinkRequest(projectName = "MyApp", fileRequest = null),
        parse("https://www.android-acs.dev/device/open/project/MyApp/file/line/5"))
  }

  @Test
  fun `an empty file path with both line and column is a plain project-open link`() {
    assertEquals(
        DeepLinkRequest(projectName = "MyApp", fileRequest = null),
        parse("https://www.android-acs.dev/device/open/project/MyApp/file/line/5/column/7"))
  }

  @Test
  fun `malformed line and column are carried through unparsed, not rejected`() {
    val request =
        parse(
            "https://www.android-acs.dev/device/open/project/MyApp/file/Main.kt/line/abc/column/xyz")
    assertEquals("abc", request?.fileRequest?.lineRaw)
    assertEquals("xyz", request?.fileRequest?.columnRaw)
  }

  @Test
  fun `missing project segment yields null`() {
    assertNull(parse("https://www.android-acs.dev/device/open/MyApp"))
  }

  @Test
  fun `project segment with no name yields null`() {
    assertNull(parse("https://www.android-acs.dev/device/open/project"))
    assertNull(parse("https://www.android-acs.dev/device/open/project/"))
  }

  @Test
  fun `file keyword with no name yields no file request`() {
    val request = parse("https://www.android-acs.dev/device/open/project/MyApp/file")
    assertEquals(DeepLinkRequest(projectName = "MyApp", fileRequest = null), request)
  }

  @Test
  fun `an empty path segment yields null`() {
    assertNull(parse("https://www.android-acs.dev/device/open/project//file/Main.kt"))
    assertNull(parse("https://www.android-acs.dev/device/open/project/MyApp//file/Main.kt"))
  }

  @Test
  fun `null uri yields null`() {
    assertNull(DeepLinkRequest.parse(null))
    assertNull(DeepLinkRequest.parseUrl(null))
  }

  @Test
  fun `wrong scheme yields null`() {
    assertNull(parse("http://www.android-acs.dev/device/open/project/MyApp"))
  }

  @Test
  fun `wrong host yields null`() {
    assertNull(parse("https://evil.example/device/open/project/MyApp"))
  }

  @Test
  fun `apex host without the www subdomain also matches`() {
    val request = parse("https://android-acs.dev/device/open/project/MyApp")
    assertEquals(DeepLinkRequest(projectName = "MyApp"), request)
  }

  @Test
  fun `wrong path prefix yields null`() {
    assertNull(parse("https://www.android-acs.dev/some/other/path/project/MyApp"))
  }

  @Test
  fun `non-canonical scheme and host case still matches`() {
    val request = parse("HTTPS://WWW.ANDROID-ACS.DEV/device/open/project/MyApp")
    assertEquals(DeepLinkRequest(projectName = "MyApp"), request)
  }

  @Test
  fun `a bare trailing 'column' keyword with no value is reported as invalid, not swallowed into the path`() {
    val request =
        parse("https://www.android-acs.dev/device/open/project/MyApp/file/Main.kt/column")
    assertEquals(
        DeepLinkRequest(
            projectName = "MyApp",
            fileRequest = PendingFileRequest(filePath = "Main.kt", lineRaw = null, columnRaw = ""),
        ),
        request)
  }

  @Test
  fun `a bare 'line' keyword immediately before a 'column' pair is reported as invalid, not swallowed into the path`() {
    val request =
        parse(
            "https://www.android-acs.dev/device/open/project/MyApp/file/Main.kt/line/column/7")
    assertEquals(
        DeepLinkRequest(
            projectName = "MyApp",
            fileRequest = PendingFileRequest(filePath = "Main.kt", lineRaw = "", columnRaw = "7"),
        ),
        request)
  }

  @Test
  fun `a real line pair followed by a bare trailing 'column' is still parsed, not swallowed whole`() {
    val request =
        parse("https://www.android-acs.dev/device/open/project/MyApp/file/Main.kt/line/5/column")
    assertEquals(
        DeepLinkRequest(
            projectName = "MyApp",
            fileRequest = PendingFileRequest(filePath = "Main.kt", lineRaw = "5", columnRaw = ""),
        ),
        request)
  }

  @Test
  fun `a bare trailing 'line' keyword with no value is reported as invalid, not swallowed into the path`() {
    val request = parse("https://www.android-acs.dev/device/open/project/MyApp/file/Main.kt/line")
    assertEquals(
        DeepLinkRequest(
            projectName = "MyApp",
            fileRequest = PendingFileRequest(filePath = "Main.kt", lineRaw = "", columnRaw = null),
        ),
        request)
  }

  @Test
  fun `the wildcard URL parses as the current project`() {
    val request =
        parse(
            "https://android-acs.dev/device/open/project/%3C%2A%3E/file/" +
                "src/main/kotlin/course/SourceLink.kt/line/11/column/5")!!
    assertTrue(request.isCurrentProject)
    assertEquals(DeepLinkRequest.WILDCARD_PROJECT, request.projectName)
    assertEquals(
        PendingFileRequest(
            filePath = "src/main/kotlin/course/SourceLink.kt",
            lineRaw = "11",
            columnRaw = "5",
            viaWildcard = true,
        ),
        request.fileRequest)
  }

  @Test
  fun `every spelling of the wildcard decodes to the same token`() {
    for (segment in listOf("%3C%2A%3E", "%3C*%3E", "%3c%2a%3e", "<*>")) {
      val request = parse("https://android-acs.dev/device/open/project/$segment")
      assertEquals(DeepLinkRequest(projectName = DeepLinkRequest.WILDCARD_PROJECT), request)
      assertTrue(request!!.isCurrentProject)
    }
  }

  @Test
  fun `a wildcard with no file is a plain project link`() {
    val request = parse("https://android-acs.dev/device/open/project/%3C%2A%3E")!!
    assertTrue(request.isCurrentProject)
    assertNull(request.fileRequest)
  }

  @Test
  fun `a named project is not the current project and its file request is not wildcard`() {
    val request = parse("https://android-acs.dev/device/open/project/MyApp/file/a.kt")!!
    assertFalse(request.isCurrentProject)
    assertFalse(request.fileRequest!!.viaWildcard)
  }

  @Test
  fun `an unknown selector is an invalid link`() {
    for (segment in listOf("%3Cx%3E", "%3C.%2A%3E", "%3C%3E", "%3C%2A%2A%3E")) {
      assertNull(parse("https://android-acs.dev/device/open/project/$segment/file/a.kt"))
    }
  }

  @Test
  fun `a name that only starts or ends with an angle bracket is still a project name`() {
    assertEquals("<my", parse("https://android-acs.dev/device/open/project/%3Cmy")!!.projectName)
    assertEquals("my>", parse("https://android-acs.dev/device/open/project/my%3E")!!.projectName)
  }

  @Test
  fun `a wildcard is not confused with a project or directory named line`() {
    val request =
        parse("https://android-acs.dev/device/open/project/%3C%2A%3E/file/line/Notes.txt/line/3")!!
    assertTrue(request.isCurrentProject)
    assertEquals("line/Notes.txt", request.fileRequest!!.filePath)
    assertEquals("3", request.fileRequest!!.lineRaw)

    val named = parse("https://android-acs.dev/device/open/project/line/file/a.kt/line/3")!!
    assertEquals("line", named.projectName)
    assertFalse(named.isCurrentProject)
  }

  @Test
  fun `custom scheme fallback parses open project links`() {
    assertEquals(
        DeepLinkRequest(projectName = "MyApp"),
        parse("acs://open/project/MyApp"))
    assertEquals(
        DeepLinkRequest(
            projectName = "MyApp",
            fileRequest = PendingFileRequest(filePath = "Main.kt", lineRaw = "42", columnRaw = "7"),
        ),
        parse("acs://open/project/MyApp/file/Main.kt/line/42/column/7"))
    assertEquals(DeepLinkRequest(projectName = "MyApp"), parse("acs:///open/project/MyApp"))
    assertEquals(DeepLinkRequest(projectName = "MyApp"), parse("acs:/open/project/MyApp"))
  }

  @Test
  fun `custom scheme rejects unknown prefixes`() {
    assertNull(parse("acs://open/other/MyApp"))
    assertNull(parse("acs://other/project/MyApp"))
    assertNull(parse("acs://open/project"))
  }

  @Test
  fun `the length ceiling rejects an overlong path`() {
    val prefixLength = DeepLinkRequest.PATH_PREFIX.length + "MyApp/file/".length
    assertTrue(parse("https://android-acs.dev" + DeepLinkRequest.PATH_PREFIX + "MyApp/file/" + "a".repeat(DeepLinkRequest.MAX_LINK_PATH_LENGTH - prefixLength)) != null)
    assertNull(
        parse(
            "https://android-acs.dev" + DeepLinkRequest.PATH_PREFIX + "MyApp/file/" +
                "a".repeat(DeepLinkRequest.MAX_LINK_PATH_LENGTH - prefixLength + 1)))
  }
}
