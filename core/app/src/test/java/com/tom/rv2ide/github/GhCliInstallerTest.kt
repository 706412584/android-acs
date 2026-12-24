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
package com.tom.rv2ide.github

import com.tom.rv2ide.utils.GhCliPaths
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPOutputStream

/** 按需下载的 gh 安装器：解包只取 bin/gh + LICENSE、保留可执行位、缺文件报错。 */
class GhCliInstallerTest {
  @get:Rule val tmp = TemporaryFolder()

  private fun addFile(
    tar: TarArchiveOutputStream,
    name: String,
    content: String,
    mode: Int = 0b110_100_100,
  ) {
    val bytes = content.toByteArray(StandardCharsets.UTF_8)
    val entry = TarArchiveEntry(name)
    entry.size = bytes.size.toLong()
    entry.mode = mode
    tar.putArchiveEntry(entry)
    tar.write(bytes)
    tar.closeArchiveEntry()
  }

  private fun archive(
    file: File,
    withBinary: Boolean = true,
    withLicense: Boolean = true,
  ): File {
    TarArchiveOutputStream(GZIPOutputStream(FileOutputStream(file))).use { tar ->
      tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
      if (withBinary) {
        addFile(tar, "gh_2.108.0_linux_arm64/bin/gh", "#!/bin/sh\necho gh\n", 0b111_101_101)
      }
      if (withLicense) {
        addFile(tar, "gh_2.108.0_linux_arm64/LICENSE", "MIT License")
      }
      addFile(tar, "gh_2.108.0_linux_arm64/share/man/man1/gh.1", "man page")
      addFile(tar, "gh_2.108.0_linux_arm64/share/man/man1/gh-pr-list.1", "man page")
    }
    return file
  }

  @Test
  fun extractKeepsOnlyBinaryAndLicenseWithExecutableBit() {
    val dir = tmp.newFolder()
    val tgz = archive(File(dir, "gh.tgz"))
    val out = File(dir, "out")

    GhCliInstaller.extractInto(tgz, out)

    val binary = File(out, "gh")
    assertTrue(binary.isFile)
    assertTrue("gh 必须可执行", binary.canExecute())
    assertTrue(binary.readText().contains("echo gh"))
    assertTrue(File(out, "LICENSE").isFile)
    assertFalse("man page 不应落盘", File(out, "share").exists())
    assertEquals(2, out.listFiles()?.size)
  }

  @Test
  fun extractFailsWhenBinaryMissing() {
    val dir = tmp.newFolder()
    val tgz = archive(File(dir, "gh.tgz"), withBinary = false)
    try {
      GhCliInstaller.extractInto(tgz, File(dir, "out"))
      fail("缺少 bin/gh 应抛 IOException")
    } catch (expected: IOException) {
      assertTrue(expected.message.orEmpty().contains("bin/gh"))
    }
  }

  @Test
  fun extractFailsOnCorruptArchive() {
    val dir = tmp.newFolder()
    val bad = File(dir, "bad.tgz").apply { writeText("not a tar.gz") }
    try {
      GhCliInstaller.extractInto(bad, File(dir, "out"))
      fail("损坏归档应抛 IOException")
    } catch (expected: IOException) {
      assertNotNull(expected.message)
    }
  }

  @Test
  fun versionedLayoutAndInstalledDetection() {
    val filesDir = tmp.newFolder("files")
    val binary = GhCliPaths.binary(filesDir)
    assertEquals(
      File(filesDir, "gh/${GhCliPaths.VERSION}/gh").absolutePath,
      binary.absolutePath,
    )
    assertFalse(GhCliPaths.isInstalled(filesDir))
    assertNull(GhCliPaths.bindingHost(filesDir))

    binary.parentFile?.mkdirs()
    binary.writeText("#!/bin/sh\n")
    assertTrue(GhCliPaths.isInstalled(filesDir))
    assertEquals(binary.absolutePath, GhCliPaths.bindingHost(filesDir))
    assertEquals("/usr/local/bin/gh", GhCliPaths.GUEST_BIN)
  }
}
