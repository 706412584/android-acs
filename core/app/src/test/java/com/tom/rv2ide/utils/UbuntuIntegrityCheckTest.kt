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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 文件系统完整性检查（纯函数，临时目录）。 */
class UbuntuIntegrityCheckTest {

  @get:Rule val temp = TemporaryFolder()

  private fun baseLayout(root: File, osRelease: String): File {
    File(root, "usr/bin").mkdirs()
    File(root, ProotLayout.MARKER).writeText(UbuntuBase.VERSION)
    File(root, "etc").mkdirs()
    File(root, "etc/os-release").writeText(osRelease)
    File(root, "etc/ssl/certs").mkdirs()
    File(root, "etc/ssl/certs/ca-certificates.crt").writeText("certs")
    File(root, "etc/resolv.conf").writeText("nameserver 223.5.5.5\n")
    return root
  }

  private fun result(results: List<CheckResult>, item: String): CheckResult =
      results.first { it.item == item }

  @Test
  fun completeNonDebianRootfsPassesAllChecks() {
    val root = baseLayout(temp.newFolder("alpine"), "ID=alpine\nVERSION_ID=\"3.19\"\n")
    val results = UbuntuIntegrityCheck.verifyFiles(root)
    assertTrue(results.all { it.ok })
    assertTrue(result(results, "bin-symlink").detail.contains("跳过"))
    assertTrue(result(results, "dpkg-status").detail.contains("跳过"))
    assertTrue(result(results, "apt-keyring").detail.contains("跳过"))
  }

  @Test
  fun missingFilesProduceFailedChecks() {
    val root = temp.newFolder("empty")
    val results = UbuntuIntegrityCheck.verifyFiles(root)
    assertTrue(result(results, "rootfs").ok)
    assertFalse(result(results, "marker").ok)
    assertFalse(result(results, "usr-bin").ok)
    assertFalse(result(results, "os-release").ok)
    assertFalse(result(results, "ca-certificates").ok)
    assertFalse(result(results, "resolv-conf").ok)
  }

  @Test
  fun ubuntuRequiresBinSymlinkAptStatusAndKeyring() {
    val root =
        baseLayout(temp.newFolder("ubuntu"), "ID=ubuntu\nVERSION_ID=\"24.04\"\n")
    File(root, "usr/bin/apt-get").writeText("#!/bin/sh\n")
    File(root, "var/lib/dpkg").mkdirs()
    File(root, "var/lib/dpkg/status").writeText("Package: bash\n\n")
    // /bin 存在但不是符号链接
    File(root, "bin").mkdirs()
    val missingKeyring = UbuntuIntegrityCheck.verifyFiles(root)
    assertFalse(result(missingKeyring, "bin-symlink").ok)
    assertTrue(result(missingKeyring, "dpkg-status").ok)
    assertFalse(result(missingKeyring, "apt-keyring").ok)

    File(root, "usr/share/keyrings").mkdirs()
    File(root, "usr/share/keyrings/ubuntu-archive-keyring.gpg").writeText("gpg")
    val withKeyring = UbuntuIntegrityCheck.verifyFiles(root)
    assertTrue(result(withKeyring, "apt-keyring").ok)
  }

  @Test
  fun emptyCaBundleAndDpkgStatusFail() {
    val root =
        baseLayout(temp.newFolder("broken"), "ID=ubuntu\nVERSION_ID=\"24.04\"\n")
    File(root, "etc/ssl/certs/ca-certificates.crt").writeText("")
    File(root, "usr/bin/apt").writeText("")
    File(root, "var/lib/dpkg").mkdirs()
    File(root, "var/lib/dpkg/status").writeText("")
    val results = UbuntuIntegrityCheck.verifyFiles(root)
    assertFalse(result(results, "ca-certificates").ok)
    assertFalse(result(results, "dpkg-status").ok)
    assertFalse(result(results, "apt-keyring").ok)
  }
}
