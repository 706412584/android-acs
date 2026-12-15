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

import com.tom.rv2ide.proot.ProotLayout
import com.tom.rv2ide.proot.UbuntuBase
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** rootfs 名称校验、os-release 解析与注册表扫描/切换。 */
class UbuntuRootfsRegistryTest {

  @get:Rule val temp = TemporaryFolder()

  private fun makeRootfs(linuxDir: File, name: String, osRelease: String): File {
    val dir = File(linuxDir, name)
    File(dir, "usr/bin").mkdirs()
    File(dir, ProotLayout.MARKER).writeText(UbuntuBase.VERSION)
    File(dir, "etc").mkdirs()
    File(dir, "etc/os-release").writeText(osRelease)
    return dir
  }

  @Test
  fun rootfsNamesRejectTraversalAndReservedDirs() {
    assertTrue(UbuntuRootfsRegistry.isValidRootfsName("ubuntu-26.04"))
    assertTrue(UbuntuRootfsRegistry.isValidRootfsName("Debian_12.v1"))
    assertFalse(UbuntuRootfsRegistry.isValidRootfsName(""))
    assertFalse(UbuntuRootfsRegistry.isValidRootfsName("."))
    assertFalse(UbuntuRootfsRegistry.isValidRootfsName(".."))
    assertFalse(UbuntuRootfsRegistry.isValidRootfsName("../evil"))
    assertFalse(UbuntuRootfsRegistry.isValidRootfsName("a/b"))
    assertFalse(UbuntuRootfsRegistry.isValidRootfsName("a\\b"))
    assertFalse(UbuntuRootfsRegistry.isValidRootfsName("has space"))
    assertFalse(UbuntuRootfsRegistry.isValidRootfsName("foo..bar"))
    assertFalse(UbuntuRootfsRegistry.isValidRootfsName("snapshots"))
    assertFalse(UbuntuRootfsRegistry.isValidRootfsName("cache"))
    assertFalse(UbuntuRootfsRegistry.isValidRootfsName(ProotLayout.STAGING_NAME))
  }

  @Test
  fun parseOsReleaseHandlesQuotesCommentsAndExport() {
    val text =
        """
        # comment
        NAME="Ubuntu"
        ID=ubuntu
        VERSION_ID="24.04"
        VERSION="24.04.1 LTS (Noble Numbat)"
        PRETTY_NAME='Ubuntu 24.04.1 LTS'
        export EXTRA="a\"b\\c"
        """
            .trimIndent()
    val fields = UbuntuRootfsRegistry.parseOsRelease(text)
    assertEquals("Ubuntu", fields["NAME"])
    assertEquals("ubuntu", fields["ID"])
    assertEquals("24.04", fields["VERSION_ID"])
    assertEquals("Ubuntu 24.04.1 LTS", fields["PRETTY_NAME"])
    assertEquals("a\"b\\c", fields["EXTRA"])
  }

  @Test
  fun detectDistroVersionReadsOsRelease() {
    val root = temp.newFolder("root")
    File(root, "etc").mkdirs()
    File(root, "etc/os-release").writeText("ID=\"debian\"\nVERSION_ID=\"12\"\n")
    assertEquals(Pair("debian", "12"), UbuntuRootfsRegistry.detectDistroVersion(root))
    val missing = temp.newFolder("no-os-release")
    assertEquals(Pair("unknown", "unknown"), UbuntuRootfsRegistry.detectDistroVersion(missing))
  }

  @Test
  fun scanDiscoversValidRootfsAndIgnoresReservedDirs() {
    val linuxDir = temp.newFolder("linux")
    val defaultName = UbuntuRootfsRegistry.DEFAULT_ROOTFS_NAME
    makeRootfs(linuxDir, defaultName, "ID=ubuntu\nVERSION_ID=\"26.04\"\nVERSION=\"26.04.1 LTS\"\n")
    makeRootfs(linuxDir, "debian-12", "ID=debian\nVERSION_ID=\"12\"\n")
    File(linuxDir, "not-a-rootfs").mkdirs()
    makeRootfs(linuxDir, "snapshots", "ID=ubuntu\nVERSION_ID=\"24.04\"\n")
    File(linuxDir, ".hidden").mkdirs()

    val entries = UbuntuRootfsRegistry.scanDir(linuxDir)
    assertEquals(setOf(defaultName, "debian-12"), entries.map { it.id }.toSet())

    val defaultEntry = entries.first { it.id == UbuntuRootfsRegistry.DEFAULT_ID }
    assertEquals("ubuntu", defaultEntry.distro)
    assertEquals(UbuntuBase.VERSION, defaultEntry.version)
    assertEquals(File(linuxDir, defaultName).absolutePath, defaultEntry.path)

    val debian = entries.first { it.id == "debian-12" }
    assertEquals("debian", debian.distro)
    assertEquals("12", debian.version)

    assertEquals(UbuntuRootfsRegistry.DEFAULT_ID, UbuntuRootfsRegistry.activeIdIn(linuxDir))
    assertEquals(defaultName, UbuntuRootfsRegistry.activeRootfsNameIn(linuxDir))
  }

  @Test
  fun setActiveAndRemoveProtectActiveAndFallback() {
    val linuxDir = temp.newFolder("linux")
    val defaultName = UbuntuRootfsRegistry.DEFAULT_ROOTFS_NAME
    makeRootfs(linuxDir, defaultName, "ID=ubuntu\nVERSION_ID=\"26.04\"\n")
    makeRootfs(linuxDir, "custom", "ID=alpine\nVERSION_ID=\"3.19\"\n")
    UbuntuRootfsRegistry.scanDir(linuxDir)

    assertTrue(UbuntuRootfsRegistry.setActiveIn(linuxDir, "custom"))
    assertEquals("custom", UbuntuRootfsRegistry.activeIdIn(linuxDir))
    assertEquals("custom", UbuntuRootfsRegistry.activeRootfsNameIn(linuxDir))
    assertFalse(UbuntuRootfsRegistry.setActiveIn(linuxDir, "missing-id"))

    // 默认位置：拒绝删除激活项，也拒绝删除最后一项
    assertFalse(UbuntuRootfsRegistry.removeIn(linuxDir, "custom"))
    assertTrue(File(linuxDir, "custom").isDirectory)

    // force 删除激活项：回退到默认项并删除目录
    assertTrue(UbuntuRootfsRegistry.removeIn(linuxDir, "custom", force = true))
    assertFalse(File(linuxDir, "custom").exists())
    assertEquals(UbuntuRootfsRegistry.DEFAULT_ID, UbuntuRootfsRegistry.activeIdIn(linuxDir))

    // 最后一项也受保护（非 force）
    assertFalse(UbuntuRootfsRegistry.removeIn(linuxDir, defaultName))
  }

  @Test
  fun upsertFillsDistroFromOsReleaseAndRejectsUnsafePaths() {
    val linuxDir = temp.newFolder("linux")
    val dir = makeRootfs(linuxDir, "alpine", "ID=alpine\nVERSION_ID=\"3.20\"\n")
    val entry =
        RootfsEntry(
            id = "alpine",
            name = "",
            distro = "",
            version = "",
            path = dir.absolutePath,
            source = "test",
            createdAt = 123L,
        )
    assertTrue(UbuntuRootfsRegistry.upsertIn(linuxDir, entry))
    val saved = UbuntuRootfsRegistry.listIn(linuxDir).first { it.id == "alpine" }
    assertEquals("alpine", saved.name)
    assertEquals("alpine", saved.distro)
    assertEquals("3.20", saved.version)
    assertNotNull(saved.marker)

    val unsafe =
        RootfsEntry(
            id = "evil",
            name = "evil",
            distro = "x",
            version = "1",
            path = File(temp.root, "outside").absolutePath,
            source = "test",
            createdAt = 1L,
        )
    assertFalse(UbuntuRootfsRegistry.upsertIn(linuxDir, unsafe))
    assertNull(UbuntuRootfsRegistry.listIn(linuxDir).firstOrNull { it.id == "evil" })
  }
}
