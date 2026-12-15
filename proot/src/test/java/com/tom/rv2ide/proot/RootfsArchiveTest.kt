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

package com.tom.rv2ide.proot

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RootfsArchiveTest {

  @get:Rule val tmp = TemporaryFolder()

  private fun oct(s: String) = s.toInt(8)

  /** 记录软链与权限调用的替身；Windows 上无特权不能真的创建软链。 */
  private class RecordingOps(private val base: File) : FileOps {
    val symlinks = mutableListOf<Pair<String, String>>()
    val chmods = mutableListOf<Pair<String, Int>>()

    private fun rel(f: File) = f.toRelativeString(base).replace('\\', '/')

    override fun symlink(target: String, link: File) {
      symlinks += target to rel(link)
    }

    override fun hardlink(existing: File, link: File) {
      existing.inputStream().use { input -> link.outputStream().use { input.copyTo(it) } }
    }

    override fun chmod(path: File, mode: Int) {
      chmods += rel(path) to mode
    }
  }

  private fun supportsPosix(): Boolean =
      runCatching {
            Files.getFileStore(tmp.root.toPath()).supportsFileAttributeView("posix")
          }
          .getOrDefault(false)

  @Test
  fun roundTripDirectoriesAndFiles() {
    val rootfs = tmp.newFolder("rootfs")
    File(rootfs, "usr/bin").mkdirs()
    File(rootfs, "etc").mkdirs()
    File(rootfs, "usr/bin/bash").writeText("BASH")
    File(rootfs, "etc/hostname").writeText("acs")
    val archive = File(tmp.root, "roundtrip.tar.gz")
    val progress = mutableListOf<Pair<Long, Long>>()

    RootfsArchive.pack(rootfs, archive) { files, bytes -> progress += files to bytes }
    assertTrue(archive.isFile)
    assertTrue(progress.isNotEmpty())
    val entries = 5L // usr, usr/bin, usr/bin/bash, etc, etc/hostname
    assertEquals(entries to 7L, progress.last())

    val dest = tmp.newFolder("extracted")
    val ops = RecordingOps(dest)
    RootfsExtractor.extract(archive, dest, ops)
    assertEquals("BASH", File(dest, "usr/bin/bash").readText())
    assertEquals("acs", File(dest, "etc/hostname").readText())
    assertTrue(File(dest, "usr").isDirectory)
    assertTrue(File(dest, "usr/bin").isDirectory)
  }

  @Test
  fun preservesFileModeOnPosixFileSystems() {
    assumeTrue("当前文件系统不支持 POSIX 权限", supportsPosix())
    val rootfs = tmp.newFolder("rootfs-mode")
    File(rootfs, "usr/bin").mkdirs()
    val executable = File(rootfs, "usr/bin/tool").apply { writeText("TOOL") }
    Files.setPosixFilePermissions(
        executable.toPath(), PosixFilePermissions.fromString("rwxr-x--x"))
    val archive = File(tmp.root, "mode.tar.gz")

    RootfsArchive.pack(rootfs, archive)
    val dest = tmp.newFolder("extracted-mode")
    val ops = RecordingOps(dest)
    RootfsExtractor.extract(archive, dest, ops)
    assertTrue(
        "chmods=${ops.chmods}",
        "usr/bin/tool" to oct("751") in ops.chmods,
    )
  }

  @Test
  fun roundTripSymlinkWithoutFollowingIt() {
    val rootfs = tmp.newFolder("rootfs-link")
    File(rootfs, "usr/bin").mkdirs()
    File(rootfs, "usr/bin/sh").writeText("SH")
    val outside = tmp.newFolder("outside-secret")
    File(outside, "secret.txt").writeText("SECRET")
    val binLink = File(rootfs, "bin").toPath()
    val outsideLink = File(rootfs, "outside-link").toPath()
    val created =
        runCatching {
              Files.createSymbolicLink(binLink, File("usr/bin").toPath())
              Files.createSymbolicLink(outsideLink, outside.toPath())
            }
            .isSuccess
    assumeTrue("当前文件系统不支持创建符号链接", created)

    val archive = File(tmp.root, "link.tar.gz")
    val progress = mutableListOf<Pair<Long, Long>>()
    RootfsArchive.pack(rootfs, archive) { files, bytes -> progress += files to bytes }
    // usr, usr/bin, usr/bin/sh, bin, outside-link；不能把 outside-secret 里的文件打进来。
    assertEquals(5L to 2L, progress.last())

    val dest = tmp.newFolder("extracted-link")
    val ops = RecordingOps(dest)
    RootfsExtractor.extract(archive, dest, ops)
    assertTrue("usr/bin" to "bin" in ops.symlinks)
    assertTrue(outside.absolutePath to "outside-link" in ops.symlinks)
    assertFalse(File(dest, "outside-link/secret.txt").exists())
  }

  @Test
  fun skipsArchiveFileWhenItLivesInsideRootfs() {
    val rootfs = tmp.newFolder("rootfs-self")
    File(rootfs, "data.txt").writeText("DATA")
    val archive = File(rootfs, "backup.tar.gz")
    val progress = mutableListOf<Pair<Long, Long>>()

    RootfsArchive.pack(rootfs, archive) { files, bytes -> progress += files to bytes }
    assertTrue(archive.isFile)
    assertEquals(1L to 4L, progress.last())

    val dest = tmp.newFolder("extracted-self")
    RootfsExtractor.extract(archive, dest, RecordingOps(dest))
    assertEquals("DATA", File(dest, "data.txt").readText())
    assertFalse(File(dest, "backup.tar.gz").exists())
  }
}
