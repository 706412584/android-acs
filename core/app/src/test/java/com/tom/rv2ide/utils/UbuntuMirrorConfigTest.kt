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

import com.tom.rv2ide.proot.RootfsInstaller
import com.tom.rv2ide.proot.UbuntuBase
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 镜像模式排序与离线缓存路径。 */
class UbuntuMirrorConfigTest {

  @get:Rule val temp = TemporaryFolder()

  private fun source(host: String, index: Int = 0) =
      RootfsInstaller.Source(
          url = "https://$host/ubuntu-cdimage/ubuntu-base/releases/26.04/release/file.tar.gz",
          sha256 = "sha-$index",
          aptMirrorHost = host,
      )

  private val tsinghua = source("mirrors.tuna.tsinghua.edu.cn", 1)
  private val aliyun = source("mirrors.aliyun.com", 2)
  private val huawei = source("repo.huaweicloud.com", 3)

  private val sources = listOf(tsinghua, aliyun, huawei)

  @Test
  fun autoKeepsDefaultOrder() {
    assertEquals(sources, UbuntuMirrorConfig.orderSources(sources, UbuntuMirrorConfig.MODE_AUTO))
    assertEquals(sources, UbuntuMirrorConfig.orderSources(sources, "unknown"))
  }

  @Test
  fun selectedMirrorComesFirstAndOthersKeepRelativeOrder() {
    assertEquals(
        listOf(tsinghua, aliyun, huawei),
        UbuntuMirrorConfig.orderSources(sources, UbuntuMirrorConfig.MODE_TSINGHUA),
    )
    assertEquals(
        listOf(aliyun, tsinghua, huawei),
        UbuntuMirrorConfig.orderSources(sources, UbuntuMirrorConfig.MODE_ALIYUN),
    )
    assertEquals(
        listOf(huawei, tsinghua, aliyun),
        UbuntuMirrorConfig.orderSources(sources, UbuntuMirrorConfig.MODE_HUAWEI),
    )
  }

  @Test
  fun githubGiteeModeReturnsNoCdimageSources() {
    assertTrue(
        UbuntuMirrorConfig.orderSources(sources, UbuntuMirrorConfig.MODE_GITHUB_GITEE).isEmpty())
    assertTrue(
        UbuntuMirrorConfig.cdimageSourcesForMode("arm64", UbuntuMirrorConfig.MODE_GITHUB_GITEE)
            .isEmpty())
  }

  @Test
  fun cdimageSourcesForModeReturnsOrderedSourcesWithCorrectHashes() {
    val ordered = UbuntuMirrorConfig.cdimageSourcesForMode("arm64", UbuntuMirrorConfig.MODE_ALIYUN)
    assertEquals(3, ordered.size)
    assertEquals("mirrors.aliyun.com", RootfsInstaller.hostOf(ordered[0].url))
    assertEquals("mirrors.tuna.tsinghua.edu.cn", RootfsInstaller.hostOf(ordered[1].url))
    assertEquals("repo.huaweicloud.com", RootfsInstaller.hostOf(ordered[2].url))
    assertTrue(ordered.all { it.sha256 == UbuntuBase.sha256("arm64") })
    assertTrue(ordered.all { it.aptMirrorHost != null })
  }

  @Test
  fun orderHostsMatchesMode() {
    val hosts = listOf("mirrors.tuna.tsinghua.edu.cn", "mirrors.aliyun.com", "repo.huaweicloud.com")
    assertEquals(
        listOf("repo.huaweicloud.com", "mirrors.tuna.tsinghua.edu.cn", "mirrors.aliyun.com"),
        UbuntuMirrorConfig.orderHosts(hosts, UbuntuMirrorConfig.MODE_HUAWEI),
    )
    assertEquals(hosts, UbuntuMirrorConfig.orderHosts(hosts, UbuntuMirrorConfig.MODE_GITHUB_GITEE))
  }

  @Test
  fun offlineCacheFileMatchesAbiAndShaPath() {
    val linuxDir = temp.newFolder("linux")
    val file = UbuntuMirrorConfig.offlineCacheFileIn(linuxDir, "arm64")
    val relative = file.relativeTo(linuxDir).path.replace('\\', '/')
    assertEquals("cache/arm64/${UbuntuBase.sha256("arm64")}.tar.gz", relative)
    assertFalse(file.exists())
    assertTrue(file.absolutePath.endsWith(".tar.gz"))
  }
}
