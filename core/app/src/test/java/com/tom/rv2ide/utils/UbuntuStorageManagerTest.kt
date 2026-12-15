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

package com.tom.rv2ide.utils

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 存储字节格式化与 no-follow 目录统计。 */
class UbuntuStorageManagerTest {

  @get:Rule val temp = TemporaryFolder()

  @Test
  fun formatBytesUsesBinaryUnits() {
    assertEquals("0 B", UbuntuStorageManager.formatBytes(0))
    assertEquals("0 B", UbuntuStorageManager.formatBytes(-5))
    assertEquals("512 B", UbuntuStorageManager.formatBytes(512))
    assertEquals("1023 B", UbuntuStorageManager.formatBytes(1023))
    assertEquals("1.0 KB", UbuntuStorageManager.formatBytes(1024))
    assertEquals("1.5 KB", UbuntuStorageManager.formatBytes(1536))
    assertEquals("1.0 MB", UbuntuStorageManager.formatBytes(1024L * 1024))
    assertEquals("4.0 GB", UbuntuStorageManager.formatBytes(4L * 1024 * 1024 * 1024))
    assertEquals("1.0 TB", UbuntuStorageManager.formatBytes(1024L * 1024 * 1024 * 1024))
  }

  @Test
  fun directoryBytesCountsRegularFilesRecursively() {
    val dir = temp.newFolder("root")
    File(dir, "a.txt").writeBytes(ByteArray(100))
    File(dir, "sub").mkdirs()
    File(dir, "sub/b.txt").writeBytes(ByteArray(250))
    File(dir, "sub/empty.txt").writeBytes(ByteArray(0))
    assertEquals(350L, UbuntuStorageManager.directoryBytes(dir))
    assertEquals(0L, UbuntuStorageManager.directoryBytes(File(dir, "missing")))
  }

  @Test
  fun directoryBytesDedupesHardlinks() {
    val dir = temp.newFolder("hardlinks")
    val a = File(dir, "a.bin").apply { writeBytes(ByteArray(128)) }
    val b = File(dir, "b.bin")
    val linked =
        try {
          Files.createLink(b.toPath(), a.toPath())
          true
        } catch (_: Exception) {
          false
        }
    assumeTrue("文件系统不支持硬链接", linked)
    val fileKey =
        runCatching {
              Files.readAttributes(
                      a.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                  .fileKey()
            }
            .getOrNull()
    assumeTrue("当前文件系统不提供 fileKey（Windows 上为 null），跳过硬链接去重断言", fileKey != null)
    assertEquals(128L, UbuntuStorageManager.directoryBytes(dir))
  }

  @Test
  fun directoryBytesDoesNotFollowSymlinkTargets() {
    val outside = temp.newFolder("outside")
    File(outside, "big.bin").writeBytes(ByteArray(2048))
    val dir = temp.newFolder("withlink")
    File(dir, "real.bin").writeBytes(ByteArray(10))
    val link = File(dir, "link-out")
    val created =
        try {
          Files.createSymbolicLink(link.toPath(), outside.toPath())
          true
        } catch (_: Exception) {
          false
        }
    assumeTrue("创建符号链接失败（可能需要权限）", created)
    assertEquals(10L, UbuntuStorageManager.directoryBytes(dir))
  }
}
