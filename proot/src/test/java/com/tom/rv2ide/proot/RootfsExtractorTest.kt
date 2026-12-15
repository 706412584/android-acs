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
import java.io.IOException
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RootfsExtractorTest {

  @get:Rule val tmp = TemporaryFolder()

  private lateinit var dest: File

  @Before
  fun setUp() {
    dest = tmp.newFolder("rootfs")
  }

  private fun oct(s: String) = s.toInt(8)

  /** 记录调用的文件操作替身。软链只记录不真建：Windows 上建软链需要特权。 */
  private class RecordingOps(
      private val symlinkFails: Boolean = false,
      private val hardlinkFails: Boolean = true,
  ) : FileOps {
    val symlinks = mutableListOf<Pair<String, String>>()
    val hardlinks = mutableListOf<Pair<String, String>>()
    val chmods = mutableListOf<Pair<String, Int>>()
    lateinit var base: File

    private fun rel(f: File) = f.toRelativeString(base).replace('\\', '/')

    override fun symlink(target: String, link: File) {
      if (symlinkFails) {
        throw IOException("EPERM")
      }
      symlinks += target to rel(link)
    }

    override fun hardlink(existing: File, link: File) {
      if (hardlinkFails) {
        throw IOException("EACCES")
      }
      hardlinks += rel(existing) to rel(link)
    }

    override fun chmod(path: File, mode: Int) {
      chmods += rel(path) to mode
    }
  }

  private sealed class Item {
    data class Dir(val name: String, val mode: Int) : Item()

    data class Regular(val name: String, val content: String, val mode: Int) : Item()

    data class Symlink(val name: String, val target: String) : Item()

    data class Hardlink(val name: String, val target: String, val mode: Int) : Item()
  }

  private fun archive(vararg items: Item): File {
    val file = tmp.newFile("rootfs-${System.nanoTime()}.tar.gz")
    TarArchiveOutputStream(GzipCompressorOutputStream(file.outputStream())).use { tar ->
      for (item in items) {
        when (item) {
          is Item.Dir -> {
            val e = TarArchiveEntry(item.name)
            e.mode = item.mode
            tar.putArchiveEntry(e)
            tar.closeArchiveEntry()
          }
          is Item.Regular -> {
            val bytes = item.content.toByteArray()
            val e = TarArchiveEntry(item.name)
            e.mode = item.mode
            e.size = bytes.size.toLong()
            tar.putArchiveEntry(e)
            tar.write(bytes)
            tar.closeArchiveEntry()
          }
          is Item.Symlink -> {
            val e = TarArchiveEntry(item.name, TarConstants.LF_SYMLINK)
            e.linkName = item.target
            tar.putArchiveEntry(e)
            tar.closeArchiveEntry()
          }
          is Item.Hardlink -> {
            val e = TarArchiveEntry(item.name, TarConstants.LF_LINK)
            e.linkName = item.target
            e.mode = item.mode
            tar.putArchiveEntry(e)
            tar.closeArchiveEntry()
          }
        }
      }
    }
    return file
  }

  private fun extract(archive: File, ops: RecordingOps): RecordingOps {
    ops.base = dest
    RootfsExtractor.extract(archive, dest, ops)
    return ops
  }

  @Test
  fun regularFilesGetFullPermissionBits() {
    val ops =
        extract(
            archive(
                Item.Dir("usr/", oct("40755")),
                Item.Dir("usr/bin/", oct("40755")),
                Item.Regular("usr/bin/bash", "BASH", oct("100755")),
                Item.Regular("etc/shadow", "x", oct("100640")),
            ),
            RecordingOps(),
        )
    assertEquals("BASH", File(dest, "usr/bin/bash").readText())
    // 只取低 9 位：文件类型位不能传给 chmod。
    assertTrue("usr/bin/bash" to oct("755") in ops.chmods)
    assertTrue("etc/shadow" to oct("640") in ops.chmods)
  }

  @Test
  fun directoryModesAppliedLastDeepestFirstAndOwnerRwxForced() {
    val ops =
        extract(
            archive(
                Item.Dir("usr/", oct("40555")),
                Item.Dir("usr/share/", oct("40500")),
                Item.Regular("usr/share/a.txt", "a", oct("100644")),
            ),
            RecordingOps(),
        )
    val names = ops.chmods.map { it.first }
    val file = names.indexOf("usr/share/a.txt")
    val share = names.indexOf("usr/share")
    val usr = names.indexOf("usr")
    assertTrue("目录权限在文件之后设置", share > file && usr > file)
    assertTrue("深的目录先设置", share < usr)
    // 所有者至少要能读写和进入目录，否则后续无法在里面创建文件。
    assertEquals(oct("755"), ops.chmods[usr].second)
    assertEquals(oct("700"), ops.chmods[share].second)
  }

  @Test
  fun symlinksRecreatedVerbatim() {
    val ops =
        extract(
            archive(
                Item.Symlink("bin", "usr/bin"),
                Item.Symlink("etc/alternatives/awk", "/usr/bin/mawk"),
            ),
            RecordingOps(),
        )
    assertTrue("usr/bin" to "bin" in ops.symlinks)
    assertTrue("/usr/bin/mawk" to "etc/alternatives/awk" in ops.symlinks)
    // 不能被写成空的普通文件。
    assertFalse(File(dest, "bin").isFile)
  }

  @Test
  fun failedSymlinkFallsBackToCopyOfTarget() {
    extract(
        archive(
            Item.Regular("usr/bin/dash", "DASH", oct("100755")),
            // 相对目标：相对链接所在的目录。
            Item.Symlink("usr/bin/sh", "dash"),
            // 绝对目标：相对 rootfs 根目录。
            Item.Symlink("bin/sh", "/usr/bin/dash"),
            // 目标始终不存在：放弃，不留空文件。
            Item.Symlink("usr/bin/missing", "nowhere"),
        ),
        RecordingOps(symlinkFails = true),
    )
    assertEquals("DASH", File(dest, "usr/bin/sh").readText())
    assertEquals("DASH", File(dest, "bin/sh").readText())
    assertFalse(File(dest, "usr/bin/missing").exists())
  }

  @Test
  fun hardlinkUsedWhenAllowed() {
    val ops =
        extract(
            archive(
                Item.Regular("usr/bin/perl", "PERL", oct("100755")),
                Item.Hardlink("usr/bin/perl5.38", "usr/bin/perl", oct("100755")),
            ),
            RecordingOps(hardlinkFails = false),
        )
    assertEquals(listOf("usr/bin/perl" to "usr/bin/perl5.38"), ops.hardlinks)
  }

  @Test
  fun failedHardlinkFallsBackToSymlink() {
    val ops =
        extract(
            archive(
                Item.Regular("usr/bin/perl", "PERL", oct("100755")),
                Item.Hardlink("usr/bin/perl5.38", "usr/bin/perl", oct("100755")),
            ),
            RecordingOps(hardlinkFails = true),
        )
    // 不能把 10MB 的多调用二进制逐个复制成上百份，用相对软链指向原文件。
    assertEquals(listOf("perl" to "usr/bin/perl5.38"), ops.symlinks)
    assertFalse(File(dest, "usr/bin/perl5.38").exists())
  }

  @Test
  fun failedHardlinkAndSymlinkFallsBackToCopyWithMode() {
    val ops =
        extract(
            archive(
                Item.Regular("usr/bin/perl", "PERL", oct("100755")),
                Item.Hardlink("usr/bin/perl5.38", "usr/bin/perl", oct("100755")),
            ),
            RecordingOps(symlinkFails = true, hardlinkFails = true),
        )
    // 当成普通文件写会得到空文件，perl 就跑不起来了。
    assertEquals("PERL", File(dest, "usr/bin/perl5.38").readText())
    assertTrue("usr/bin/perl5.38" to oct("755") in ops.chmods)
  }

  @Test
  fun entriesEscapingDestinationAreSkipped() {
    extract(
        archive(
            Item.Regular("../evil.txt", "x", oct("100644")),
            Item.Regular("ok.txt", "ok", oct("100644")),
        ),
        RecordingOps(),
    )
    assertFalse(File(dest.parentFile, "evil.txt").exists())
    assertEquals("ok", File(dest, "ok.txt").readText())
  }

  @Test
  fun safeResolveRules() {
    assertNull(RootfsExtractor.safeResolve(dest, "../x"))
    assertNull(RootfsExtractor.safeResolve(dest, "a/../../x"))
    assertNull(RootfsExtractor.safeResolve(dest, "."))
    assertNull(RootfsExtractor.safeResolve(dest, "/"))
    // 绝对路径按 rootfs 内的路径处理。
    val etc = RootfsExtractor.safeResolve(dest, "/etc/passwd")
    assertNotNull(etc)
    assertEquals(File(dest, "etc/passwd"), etc)
  }

  @Test
  fun progressReportsFinalEntryCount() {
    val items = (1..130).map { Item.Regular("f/$it", "x", oct("100644")) }.toTypedArray()
    val calls = mutableListOf<Long>()
    val ops = RecordingOps().apply { base = dest }
    RootfsExtractor.extract(archive(*items), dest, ops) { entries, _ -> calls += entries }
    // 每 64 个条目一次，结束时再报一次总数。
    assertEquals(listOf(64L, 128L, 130L), calls)
  }
}
