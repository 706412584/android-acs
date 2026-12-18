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

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * [DeepLinkActivity][com.tom.rv2ide.activities.DeepLinkActivity] 解析校验 URI 后把请求交给
 * MainActivity 或 EditorActivityKt。目标 Activity 不得导出：否则外部应用可伪造同款 extra
 * 绕过校验直接打开任意项目/文件。此处读 manifest 文本断言（不依赖 Robolectric）。
 */
class DeepLinkTargetsNotExportedTest {

  private fun findManifest(): File {
    var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
    while (true) {
      val candidate = File(dir, "core/app/src/main/AndroidManifest.xml")
      if (candidate.isFile) return candidate
      val moduleCandidate = File(dir, "src/main/AndroidManifest.xml")
      if (moduleCandidate.isFile && dir.name == "app") return moduleCandidate
      val parent = dir.parentFile ?: break
      if (parent == dir) break
      dir = parent
    }
    error("AndroidManifest.xml not found from ${System.getProperty("user.dir")}")
  }

  private fun attribute(element: String, name: String): String? =
      Regex("$name\\s*=\\s*\"([^\"]*)\"").find(element)?.groupValues?.get(1)

  private fun activityElement(text: String, name: String): String? =
      Regex("""<activity\b[^>]*>""", RegexOption.DOT_MATCHES_ALL)
          .findAll(text)
          .map { it.value }
          .firstOrNull { attribute(it, "android:name") == name }

  @Test
  fun `the activities DeepLinkActivity hands a parsed request to are not exported`() {
    val text = findManifest().readText()

    for (name in listOf(".activities.MainActivity", ".activities.editor.EditorActivityKt")) {
      val element = activityElement(text, name)
      assertNotNull("activity $name not found in manifest", element)
      assertEquals("activity $name must be exported=false", "false", attribute(element!!, "android:exported"))
    }
  }

  @Test
  fun `DeepLinkActivity itself is exported`() {
    val text = findManifest().readText()
    val element = activityElement(text, ".activities.DeepLinkActivity")
    assertNotNull("DeepLinkActivity not found in manifest", element)
    assertEquals("true", attribute(element!!, "android:exported"))
    // taskAffinity 与 excludeFromRecents 必须成对保留，避免蹦床成为任务根。
    assertEquals("", attribute(element, "android:taskAffinity"))
    assertEquals("true", attribute(element, "android:excludeFromRecents"))
  }
}
