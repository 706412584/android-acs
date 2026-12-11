/*
 * This file is part of AndroidCodeStudio.
 *
 * AndroidCodeStudio is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * AndroidCodeStudio is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.activities

import com.tom.rv2ide.activities.IdeConfigurations.AcsProvider
import com.tom.rv2ide.utils.MirrorSources
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [AcsProvider.getManifestUrl]：清单必须永远来自作者可控源（GitHub 直连 raw 或
 * Gitee），**不经过 GitHub 转发站**。
 *
 * <p>回归的审查发现（2026-12-11）：旧实现把首选源的前缀（可能是
 * `https://gh-proxy.com/`）拼到 GitHub 清单上，但清单里的包 URL 仍指向
 * `github.com/.../releases/download/...`（代理并不改写清单内容）。结果是清单从
 * 转发站拿到、包却仍从已判定不可达的 GitHub 直连下载。更糟的是清单同时是包
 * sha256 的来源——转发站一旦作恶可同时替换 URL 与哈希，校验形同虚设。
 *
 * <p>探测走可替换的 [MirrorSources.setProberForTest]，测试不联网。
 */
class AcsManifestSourceTest {

  @After
  fun reset() {
    MirrorSources.setCnMirror(false)
    MirrorSources.resetProbeCache()
  }

  /** 按源前缀指定是否可用；未列出的源视为不可用。 */
  private fun available(vararg prefixes: String) {
    MirrorSources.setProberForTest { url -> if (prefixes.any { url.startsWith(it) }) 500L else null }
  }

  @Test
  fun githubDirectYieldsTheGithubManifest() {
    available("https://raw.githubusercontent.com/", "https://gitee.com/", "https://gh-proxy.com/")
    MirrorSources.setCnMirror(false)

    assertEquals(AcsProvider.GITHUB_MANIFEST_URL, AcsProvider.getManifestUrl())
  }

  /** GitHub 直连探测不通（转发站可用）：用 Gitee 清单，而不是转发站包裹的 GitHub 清单。 */
  @Test
  fun githubDownFallsBackToGiteeManifestNotAProxiedOne() {
    available("https://gitee.com/", "https://gh-proxy.com/")
    MirrorSources.setCnMirror(false)

    val url = AcsProvider.getManifestUrl()
    assertEquals(AcsProvider.MIRROR_MANIFEST_URL, url)
  }

  @Test
  fun cnBuildUsesTheGiteeManifest() {
    available("https://gitee.com/", "https://raw.githubusercontent.com/")
    MirrorSources.setCnMirror(true)

    assertEquals(AcsProvider.MIRROR_MANIFEST_URL, AcsProvider.getManifestUrl())
  }

  /** 全部探测失败（orderedBases 里仍恒有 Gitee 兜底）：Gitee 清单。 */
  @Test
  fun allProbesFailsStillYieldsGiteeManifest() {
    available()
    assertEquals(AcsProvider.MIRROR_MANIFEST_URL, AcsProvider.getManifestUrl())
  }

  /** otherManifestUrl 认得三种形态：Gitee、GitHub 直连、转发站包裹的 GitHub。 */
  @Test
  fun otherManifestUrlMapsBothWays() {
    assertEquals(
        AcsProvider.GITHUB_MANIFEST_URL, AcsProvider.otherManifestUrl(AcsProvider.MIRROR_MANIFEST_URL))
    assertEquals(
        AcsProvider.MIRROR_MANIFEST_URL, AcsProvider.otherManifestUrl(AcsProvider.GITHUB_MANIFEST_URL))
    val proxied = "https://gh-proxy.com/" + AcsProvider.GITHUB_MANIFEST_URL
    assertEquals(AcsProvider.MIRROR_MANIFEST_URL, AcsProvider.otherManifestUrl(proxied))
    // 自定义地址不回退
    assertEquals(null, AcsProvider.otherManifestUrl("https://example.com/manifest.json"))
  }
}
