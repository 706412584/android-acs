/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */

package com.tom.rv2ide.utils

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [MirrorSources] 的候选排序：按各源的实测耗时从快到慢，探测不通过的源不进候选。
 *
 * <p>回归的实机问题（2026-12-11，黑鲨实测）：同一个源在「挂代理 / 不挂代理」两种网络下
 * 表现相反（不挂代理时 Gitee 332KB/s、GitHub 0 字节；挂代理时 gh-proxy 756KB/s、
 * Gitee 129KB/s）。固定顺序的两版实现各自在另一种网络下明显变慢。
 *
 * <p>探测走可替换的 [MirrorSources.setProberForTest]，测试不联网。
 */
class MirrorSourcesTest {

  private val gitee = MirrorSources.GITEE_RELEASE_BASE
  private val github = MirrorSources.GITHUB_RELEASE_BASE

  @After
  fun reset() {
    MirrorSources.setCnMirror(false)
    MirrorSources.resetProbeCache()
  }

  /**
   * 按源前缀指定探测耗时（毫秒）；未列出的源视为不可用。
   *
   * <p>必须按前缀匹配而不是「URL 包含某片段」：转发站的探测地址形如
   * `https://gh-proxy.com/https://raw.githubusercontent.com/…`，同时包含转发站和 raw 域名，
   * 用 contains 会把两个源混在一起。
   */
  private fun probeLatencies(vararg pairs: Pair<String, Long>) {
    val table = pairs.toMap()
    MirrorSources.setProberForTest { url ->
      table.entries.firstOrNull { url.startsWith(it.key) }?.value
    }
  }

  private fun host(url: String) = url.removePrefix("https://").substringBefore('/')

  /** 模拟实机「不挂代理」：只有 Gitee 可用。 */
  @Test
  fun withoutProxyOnlyGiteeIsUsed() {
    probeLatencies("https://gitee.com/" to 900L)

    val urls = MirrorSources.candidates("jdk-debs-v1", "x.deb")
    assertEquals(listOf("$gitee/jdk-debs-v1/x.deb"), urls)
  }

  /** 模拟实机「挂代理」：GitHub 侧可用且比 Gitee 快，应排在前面。 */
  @Test
  fun withProxyGithubSourcesGoFirst() {
    probeLatencies(
        "https://gitee.com/" to 2900L,
        "https://raw.githubusercontent.com/" to 1200L, // GitHub 直连的探测地址
        "https://gh-proxy.com/" to 500L,
        "https://ghproxy.net/" to 4100L,
    )

    val urls = MirrorSources.candidates("tools-debs-v1", "x.deb")
    assertEquals(
        listOf("gh-proxy.com", "github.com", "gitee.com", "ghproxy.net"),
        urls.map { host(it) },
    )
  }

  @Test
  fun channelDoesNotAffectOrder() {
    probeLatencies("https://gitee.com/" to 900L, "https://gh-proxy.com/" to 300L)
    val regular = MirrorSources.candidates("tools-debs-v1", "x.deb").map { host(it) }
    MirrorSources.setCnMirror(true)
    val cn = MirrorSources.candidates("tools-debs-v1", "x.deb").map { host(it) }

    assertEquals(regular, cn)
  }

  /** Gitee 是最稳的源：这次探测失败也保留为最后一道兜底，而不是被剔除。 */
  @Test
  fun giteeIsKeptAsLastResortEvenWhenItsProbeFails() {
    probeLatencies("https://gh-proxy.com/" to 300L)

    val bases = MirrorSources.orderedBases()
    assertTrue(bases.first().startsWith("https://gh-proxy.com/"))
    assertEquals(gitee, bases.last())
  }

  @Test
  fun unresponsiveGithubSourcesAreLeftOut() {
    probeLatencies("https://gitee.com/" to 900L, "https://ghproxy.net/" to 2000L)

    val urls = MirrorSources.candidates("tools-debs-v1", "x.deb")
    assertFalse(urls.any { host(it) == "github.com" })
    assertFalse(urls.any { host(it) == "gh-proxy.com" })
    assertTrue(urls.any { host(it) == "ghproxy.net" })
  }

  @Test
  fun probeResultIsCached() {
    var calls = 0
    MirrorSources.setProberForTest { _ ->
      calls++
      100L
    }
    val raw = "https://raw.githubusercontent.com/x/y/refs/heads/dev/updater.json"
    MirrorSources.probe(github, raw)
    MirrorSources.probe(github, raw)
    assertEquals("第二次应命中缓存", 1, calls)

    MirrorSources.resetProbeCache()
    MirrorSources.setProberForTest { _ ->
      calls++
      100L
    }
    MirrorSources.probe(github, raw)
    assertEquals("清缓存后应重新探测", 2, calls)
  }
}
