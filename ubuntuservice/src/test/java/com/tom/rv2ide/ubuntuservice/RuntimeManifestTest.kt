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

package com.tom.rv2ide.ubuntuservice

import org.junit.Assert.assertEquals
import org.junit.Test

class RuntimeManifestTest {

  private fun assertIllegalArgument(block: () -> Unit) {
    try {
      block()
    } catch (_: IllegalArgumentException) {
      return
    }
    throw AssertionError("期望抛出 IllegalArgumentException")
  }

  private val bothAbis =
      """
      version=1.0.0
      ubuntu=26.04
      php=8.3
      asset.arm64.file=ubuntu-rootfs-arm64.tar.gz
      asset.arm64.sha256=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
      asset.arm64.size=1024
      asset.armhf.file=ubuntu-rootfs-armhf.tar.gz
      asset.armhf.sha256=bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb
      asset.armhf.size=2048
      """
          .trimIndent()

  @Test
  fun parseBothAbis() {
    val manifest = RuntimeManifest.parse(bothAbis)
    assertEquals("1.0.0", manifest.version)
    assertEquals("26.04", manifest.ubuntu)
    assertEquals("8.3", manifest.php)
    assertEquals("runtime/runtime-manifest.properties", RuntimeManifest.ASSET_PATH)

    val arm64 = manifest.assetFor("arm64")
    assertEquals("ubuntu-rootfs-arm64.tar.gz", arm64.file)
    assertEquals("a".repeat(64), arm64.sha256)
    assertEquals(1024L, arm64.size)

    val armhf = manifest.assetFor("armhf")
    assertEquals("ubuntu-rootfs-armhf.tar.gz", armhf.file)
    assertEquals("b".repeat(64), armhf.sha256)
    assertEquals(2048L, armhf.size)
  }

  @Test
  fun missingAbiThrows() {
    val onlyArm64 =
        """
        version=1.0.0
        ubuntu=26.04
        php=8.3
        asset.arm64.file=ubuntu-rootfs-arm64.tar.gz
        asset.arm64.sha256=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
        asset.arm64.size=1024
        """
            .trimIndent()
    val manifest = RuntimeManifest.parse(onlyArm64)
    assertEquals("ubuntu-rootfs-arm64.tar.gz", manifest.assetFor("arm64").file)
    assertIllegalArgument { manifest.assetFor("armhf") }
    assertIllegalArgument { manifest.assetFor("x86_64") }
  }

  @Test
  fun malformedRejected() {
    val base =
        """
        version=1.0.0
        ubuntu=26.04
        php=8.3
        asset.arm64.file=ubuntu-rootfs-arm64.tar.gz
        asset.arm64.sha256=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
        asset.arm64.size=1024
        """
            .trimIndent()

    assertIllegalArgument {
      RuntimeManifest.parse(base.replace(Regex("asset\\.arm64\\.sha256=.*"), "asset.arm64.sha256="))
    }
    assertIllegalArgument {
      RuntimeManifest.parse(base.replace(Regex("asset\\.arm64\\.sha256=.*"), "asset.arm64.sha256=   "))
    }
    assertIllegalArgument {
      RuntimeManifest.parse(base.replace(Regex("asset\\.arm64\\.size=.*"), "asset.arm64.size=abc"))
    }
    assertIllegalArgument {
      RuntimeManifest.parse(base.replace(Regex("asset\\.arm64\\.size=.*"), "asset.arm64.size=0"))
    }
    assertIllegalArgument {
      RuntimeManifest.parse(base.replace(Regex("asset\\.arm64\\.file=.*"), "asset.arm64.file="))
    }
    assertIllegalArgument { RuntimeManifest.parse("version=1.0.0\nubuntu=26.04\nphp=8.3\n") }
  }
}
