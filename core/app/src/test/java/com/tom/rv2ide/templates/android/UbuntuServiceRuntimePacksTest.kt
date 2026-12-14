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

package com.tom.rv2ide.templates.android

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 运行时包清单生成与文件校验的纯 JVM 测试（不构造 Android Context）。 */
class UbuntuServiceRuntimePacksTest {

  @get:Rule val temp = TemporaryFolder()

  @Test
  fun constantsAndPackMapMatchRuntimeContract() {
    assertEquals("ubuntu-service-runtime-v1", UbuntuServiceRuntimePacks.TAG)
    assertEquals("android-acs-ubuntu", UbuntuServiceRuntimePacks.GITEE_REPO)
    assertEquals(
        "ubuntu-service-php-26.04-arm64.tar.gz",
        UbuntuServiceRuntimePacks.ASSET_ARM64,
    )
    assertEquals(
        "ubuntu-service-php-26.04-armhf.tar.gz",
        UbuntuServiceRuntimePacks.ASSET_ARMHF,
    )
    assertEquals("26.04.1", UbuntuServiceRuntimePacks.UBUNTU_VERSION)
    assertTrue(UbuntuServiceRuntimePacks.PHP_VERSION.isNotBlank())

    val packs = UbuntuServiceRuntimePacks.packs()
    assertEquals(listOf("arm64", "armhf"), packs.keys.toList())

    val arm64 = packs.getValue("arm64")
    assertEquals("arm64", arm64.abi)
    assertEquals(UbuntuServiceRuntimePacks.ASSET_ARM64, arm64.fileName)
    assertTrue(arm64.sha256.isNotBlank())
    assertTrue(arm64.size >= 0L)

    val armhf = packs.getValue("armhf")
    assertEquals("armhf", armhf.abi)
    assertEquals(UbuntuServiceRuntimePacks.ASSET_ARMHF, armhf.fileName)
    assertTrue(armhf.sha256.isNotBlank())
    assertTrue(armhf.size >= 0L)
  }

  @Test
  fun manifestPropertiesIsDeterministicAndSortedByAbi() {
    val armhf = UbuntuServiceRuntimePacks.Pack("armhf", "b.tar.gz", "bb", 20L)
    val arm64 = UbuntuServiceRuntimePacks.Pack("arm64", "a.tar.gz", "aa", 10L)

    val first =
        UbuntuServiceRuntimePacks.manifestProperties(
            packs = linkedMapOf("armhf" to armhf, "arm64" to arm64),
            ubuntuVersion = "26.04.1",
            phpVersion = "8.3",
        )
    val second =
        UbuntuServiceRuntimePacks.manifestProperties(
            packs = linkedMapOf("arm64" to arm64, "armhf" to armhf),
            ubuntuVersion = "26.04.1",
            phpVersion = "8.3",
        )

    assertEquals(first, second)
    assertTrue(first.startsWith("version=${UbuntuServiceRuntimePacks.TAG}\n"))
    assertTrue(first.contains("ubuntu=26.04.1\n"))
    assertTrue(first.contains("php=8.3\n"))
    assertTrue(first.contains("asset.arm64.file=a.tar.gz\n"))
    assertTrue(first.contains("asset.arm64.sha256=aa\n"))
    assertTrue(first.contains("asset.arm64.size=10\n"))
    assertTrue(first.contains("asset.armhf.file=b.tar.gz\n"))
    assertTrue(first.contains("asset.armhf.sha256=bb\n"))
    assertTrue(first.contains("asset.armhf.size=20\n"))
    assertTrue(first.indexOf("asset.arm64.file=") < first.indexOf("asset.armhf.file="))
  }

  @Test
  fun defaultManifestContainsBothPacks() {
    val text = UbuntuServiceRuntimePacks.manifestProperties()

    assertTrue(text.contains("version=${UbuntuServiceRuntimePacks.TAG}\n"))
    assertTrue(text.contains("ubuntu=${UbuntuServiceRuntimePacks.UBUNTU_VERSION}\n"))
    assertTrue(text.contains("php=${UbuntuServiceRuntimePacks.PHP_VERSION}\n"))
    assertTrue(
        text.contains("asset.arm64.file=${UbuntuServiceRuntimePacks.ASSET_ARM64}\n")
    )
    assertTrue(
        text.contains("asset.armhf.file=${UbuntuServiceRuntimePacks.ASSET_ARMHF}\n")
    )
  }

  @Test
  fun verifyFileChecksExistenceSizeAndSha256() {
    val file = temp.newFile("pack.tar.gz")
    file.writeBytes("hello ubuntu runtime".toByteArray(Charsets.UTF_8))
    val sha = UbuntuServiceRuntimePacks.sha256(file)
    assertEquals(64, sha.length)

    val good =
        UbuntuServiceRuntimePacks.Pack(
            abi = "arm64",
            fileName = file.name,
            sha256 = sha,
            size = file.length(),
        )
    assertTrue(UbuntuServiceRuntimePacks.verifyFile(file, good))
    assertTrue(UbuntuServiceRuntimePacks.verifyFile(file, good.copy(sha256 = sha.uppercase())))
    assertTrue(
        "size=0 表示暂不做长度校验",
        UbuntuServiceRuntimePacks.verifyFile(file, good.copy(size = 0L)),
    )

    assertFalse(
        UbuntuServiceRuntimePacks.verifyFile(
            file,
            good.copy(sha256 = "0".repeat(64)),
        )
    )
    assertFalse(
        UbuntuServiceRuntimePacks.verifyFile(
            file,
            good.copy(size = file.length() + 1),
        )
    )
    assertFalse(
        UbuntuServiceRuntimePacks.verifyFile(
            File(temp.root, "missing.tar.gz"),
            good,
        )
    )
  }
}
