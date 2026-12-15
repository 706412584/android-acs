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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** RootfsInstaller 里不依赖 Android 环境、可以直接在 JVM 上验证的辅助逻辑。 */
class RootfsInstallerTest {

  @get:Rule val tmp = TemporaryFolder()

  @Test
  fun ubuntuLayoutRequiresUsrBinAndBinSymlink() {
    val staging = tmp.newFolder("staging")
    assertFalse(RootfsInstaller.validateStagingLayout(staging, validateUbuntuLayout = true))

    File(staging, "usr/bin").mkdirs()
    // 缺 bin 符号链接时不能算通过。
    assertFalse(RootfsInstaller.validateStagingLayout(staging, validateUbuntuLayout = true))
  }

  @Test
  fun genericLayoutAcceptsUsrOrUsrBinWithoutBinSymlink() {
    val withUsr = tmp.newFolder("with-usr")
    File(withUsr, "usr").mkdirs()
    assertTrue(RootfsInstaller.validateStagingLayout(withUsr, validateUbuntuLayout = false))
    assertFalse(RootfsInstaller.validateStagingLayout(withUsr, validateUbuntuLayout = true))

    val withUsrBin = tmp.newFolder("with-usr-bin")
    File(withUsrBin, "usr/bin").mkdirs()
    assertTrue(RootfsInstaller.validateStagingLayout(withUsrBin, validateUbuntuLayout = false))

    val empty = tmp.newFolder("empty")
    assertFalse(RootfsInstaller.validateStagingLayout(empty, validateUbuntuLayout = false))
  }

  @Test
  fun binSymlinkSatisfiesUbuntuLayout() {
    val staging = tmp.newFolder("staging-symlink")
    File(staging, "usr/bin").mkdirs()
    val link = File(staging, "bin").toPath()
    val created =
        runCatching { Files.createSymbolicLink(link, File("usr/bin").toPath()) }.isSuccess
    assumeTrue("当前文件系统不支持创建符号链接", created)
    assertTrue(RootfsInstaller.validateStagingLayout(staging, validateUbuntuLayout = true))
  }

  @Test
  fun deleteTreeNoFollowRemovesNestedRegularTree() {
    val root = tmp.newFolder("tree")
    val nested = File(root, "a/b/c").apply { mkdirs() }
    File(nested, "file.txt").writeText("x")
    File(root, "top.bin").writeText("y")

    assertTrue(RootfsInstaller.deleteTreeNoFollow(root))
    assertFalse("根目录应已删除", root.exists())
  }

  @Test
  fun deleteTreeNoFollowDoesNotDeleteSymlinkTarget() {
    val outside = tmp.newFolder("outside")
    val keep = File(outside, "keep.txt").apply { writeText("keep") }
    val root = tmp.newFolder("tree-with-link")
    File(root, "inside.txt").writeText("inside")
    val link = File(root, "link-to-outside").toPath()
    val created =
        runCatching { Files.createSymbolicLink(link, outside.toPath()) }.isSuccess
    assumeTrue("当前文件系统不支持创建符号链接", created)

    assertTrue(RootfsInstaller.deleteTreeNoFollow(root))
    assertFalse(root.exists())
    assertTrue("符号链接指向的外部目录必须保留", outside.isDirectory)
    assertEquals("keep", keep.readText())
  }

  @Test
  fun missingPathIsReportedAsDeleted() {
    val missing = File(tmp.root, "does-not-exist")
    assertTrue(RootfsInstaller.deleteTreeNoFollow(missing))
  }
}
