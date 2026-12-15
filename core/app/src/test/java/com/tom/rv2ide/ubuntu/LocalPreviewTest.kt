/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidCodeStudio is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.ubuntu

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/** 预览地址与端口校验的纯逻辑测试。 */
class LocalPreviewTest {

  @Test
  fun previewUrlPointsToLoopback() {
    assertEquals("http://127.0.0.1:8080/", LocalPreview.previewUrl(8080))
    assertEquals("http://127.0.0.1:1/", LocalPreview.previewUrl(1))
    assertEquals("http://127.0.0.1:65535/", LocalPreview.previewUrl(65535))
  }

  private fun assertRejects(block: () -> Unit) {
    try {
      block()
      fail("应当抛出 IllegalArgumentException")
    } catch (_: IllegalArgumentException) {
      // 预期结果。
    }
  }

  @Test
  fun previewUrlRejectsInvalidPorts() {
    assertRejects { LocalPreview.previewUrl(0) }
    assertRejects { LocalPreview.previewUrl(65536) }
    assertRejects { LocalPortForwarder(0) }
  }
}
