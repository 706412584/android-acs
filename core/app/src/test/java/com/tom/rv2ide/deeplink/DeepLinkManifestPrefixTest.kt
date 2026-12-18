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
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 深链路径前缀在两处声明：`DeepLinkRequest`（生成/解析 URL）与 `AndroidManifest.xml`
 * （决定系统是否把链接交给应用）。纯文本读 manifest，避免两处漂移导致生成的链接只打开浏览器。
 */
class DeepLinkManifestPrefixTest {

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

  private fun dataElements(manifestText: String): List<String> =
      Regex("""<data\b[^>]*>""", RegexOption.DOT_MATCHES_ALL)
          .findAll(manifestText)
          .map { it.value }
          .toList()

  @Test
  fun `the manifest deep-link filter matches the scheme, host and path buildUrl emits`() {
    val manifest = findManifest()
    val text = manifest.readText()

    val url = DeepLinkRequest.buildUrl("MyApp", "Main.kt", line = 1, column = 1)!!
    val scheme = url.substringBefore("://")
    val rest = url.substringAfter("://")
    val host = rest.substringBefore('/')
    val path = "/" + rest.substringAfter('/')

    assertEquals(DeepLinkRequest.SCHEME, scheme)
    assertTrue(host in DeepLinkRequest.HOSTS)
    assertTrue(path.startsWith(DeepLinkRequest.PATH_PREFIX))

    val elements = dataElements(text)
    for (expectedHost in DeepLinkRequest.HOSTS) {
      val matching =
          elements.filter {
            attribute(it, "android:scheme") == DeepLinkRequest.SCHEME &&
                attribute(it, "android:host") == expectedHost &&
                attribute(it, "android:pathPrefix") == DeepLinkRequest.PATH_PREFIX
          }
      assertTrue("missing <data> for host $expectedHost", matching.isNotEmpty())
      for (element in matching) {
        assertTrue(path.startsWith(attribute(element, "android:pathPrefix")!!))
      }
    }
  }

  @Test
  fun `the custom scheme fallback filter matches the constants`() {
    val text = findManifest().readText()
    val elements = dataElements(text)
    val custom =
        elements.filter {
          attribute(it, "android:scheme") == DeepLinkRequest.CUSTOM_SCHEME &&
              attribute(it, "android:host") == DeepLinkRequest.CUSTOM_HOST &&
              attribute(it, "android:pathPrefix") == DeepLinkRequest.CUSTOM_HOST_PATH_PREFIX
        }
    assertTrue("missing <data> for custom scheme fallback", custom.isNotEmpty())

    assertNotNull(DeepLinkRequest.parseUrl("acs://open/project/MyApp"))
    assertEquals("MyApp", DeepLinkRequest.parseUrl("acs://open/project/MyApp")?.projectName)
    assertEquals(
        "MyApp", DeepLinkRequest.parseUrl("acs://open/project/MyApp/file/a.kt")?.projectName)
  }
}
