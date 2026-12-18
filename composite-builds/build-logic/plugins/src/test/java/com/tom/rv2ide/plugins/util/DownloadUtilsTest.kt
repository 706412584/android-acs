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

package com.tom.rv2ide.plugins.util

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import org.gradle.api.logging.Logging
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** build-logic 自测：已下载且校验和一致的本地文件不触发网络请求。 */
class DownloadUtilsTest {

  @Test
  fun keepsExistingFileWithMatchingChecksum() {
    val dir = Files.createTempDirectory("download-utils-test").toFile()
    try {
      val file = File(dir, "artifact.bin")
      file.writeText("already-downloaded")
      val expected = sha256(file.readBytes())

      // 若实现走到网络分支会因 example.invalid 解析失败而抛异常，测试即失败。
      DownloadUtils.doDownload(
        file,
        "https://example.invalid/should-not-be-requested",
        expected,
        Logging.getLogger(DownloadUtilsTest::class.java),
      )

      assertTrue(file.exists())
      assertEquals("already-downloaded", file.readText())
    } finally {
      dir.deleteRecursively()
    }
  }

  private fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256")
      .digest(bytes)
      .joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
}
