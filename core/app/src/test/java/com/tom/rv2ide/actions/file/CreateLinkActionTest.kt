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

package com.tom.rv2ide.actions.file

import com.tom.rv2ide.deeplink.DeepLinkRequest
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [CreateLinkAction] 的纯逻辑部分：决定链接可以命名哪个路径，以及光标 0-based → 1-based 转换。
 */
class CreateLinkActionTest {
  private val project = File("/storage/emulated/0/AndroidIDEProjects/MyApp")

  @Test
  fun `a file inside the project relativises to a slash-separated path`() {
    assertEquals(
        "app/src/main/Main.kt",
        projectRelativePathOrNull(project, File(project, "app/src/main/Main.kt")))
  }

  @Test
  fun `a file at the project root relativises to its bare name`() {
    assertEquals(
        "settings.gradle.kts", projectRelativePathOrNull(project, File(project, "settings.gradle.kts")))
  }

  @Test
  fun `a file outside the project is refused rather than escaping with dot-dot`() {
    assertNull(
        projectRelativePathOrNull(
            project, File("/storage/emulated/0/Download/secrets.txt")))

    val sibling =
        File("/storage/emulated/0/AndroidIDEProjects/OtherApp/app/Main.kt")
    assertNull(projectRelativePathOrNull(project, sibling))

    assertNull(projectRelativePathOrNull(project, project.parentFile!!))
  }

  @Test
  fun `the project directory itself has no relative path to name`() {
    assertNull(projectRelativePathOrNull(project, project))
  }

  @Test
  fun `a hidden file inside the project is allowed`() {
    assertEquals(".gitignore", projectRelativePathOrNull(project, File(project, ".gitignore")))
  }

  @Test
  fun `an unrelated absolute path elsewhere on the filesystem is refused`() {
    assertNull(projectRelativePathOrNull(project, File("/data/local/tmp/Main.kt")))
  }

  @Test
  fun `the cursor is converted from zero-based to one-based`() {
    assertEquals(1 to 1, oneBasedCursorPosition(0, 0))
    assertEquals(10 to 5, oneBasedCursorPosition(9, 4))
  }

  @Test
  fun `a cursor at the very start of a file still yields a link`() {
    val (line, column) = oneBasedCursorPosition(0, 0)
    assertTrue(
        DeepLinkRequest.buildUrl("MyApp", "Main.kt", line, column)!!
            .endsWith("/file/Main.kt/line/1/column/1"))
    assertNull(DeepLinkRequest.buildUrl("MyApp", "Main.kt", 0, 0))
  }

  @Test
  fun `a project literally named like the wildcard gets no link`() {
    val wildcardNamed = File("/storage/emulated/0/AndroidIDEProjects/<*>")
    val relative = projectRelativePathOrNull(wildcardNamed, File(wildcardNamed, "Main.kt"))
    assertEquals("Main.kt", relative)
    assertNull(DeepLinkRequest.buildUrl(wildcardNamed.name, relative, 1, 1))
  }

  @Test
  fun `a generated link never contains the wildcard`() {
    val url = DeepLinkRequest.buildUrl("MyApp", "app/Main.kt", 3, 4)!!
    assertFalse(url.contains("%3C"))
    assertFalse(url.contains("<"))
  }
}
