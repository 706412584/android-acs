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
 * [MirrorSources] 的候选排序：渠道决定首尾，GitHub 可达性决定是否包含直连。
 *
 * <p>回归的实机问题（2026-12-11）：此前所有组件镜像写死 Gitee 单源，网络正常的
 * 常规版用户也被迫走限速镜像。这组测试把「谁在前、谁在后、直连何时跳过」钉住。
 */
class MirrorSourcesTest {

  @After
  fun reset() {
    MirrorSources.setCnMirror(false)
    MirrorSources.resetProbeCache()
  }

  /** 用反射把探测缓存钉成指定结果，避免测试里真的去连 github.com。 */
  private fun pinProbe(reachable: Boolean, ageMs: Long = 0) {
    val resultField = MirrorSources::class.java.getDeclaredField("githubProbeResult")
    resultField.isAccessible = true
    resultField.set(MirrorSources, reachable)
    val atField = MirrorSources::class.java.getDeclaredField("githubProbeAt")
    atField.isAccessible = true
    atField.set(MirrorSources, System.currentTimeMillis() - ageMs)
  }

  @Test
  fun regularBuildPutsGiteeLast() {
    MirrorSources.setCnMirror(false)
    pinProbe(reachable = true)
    val urls = MirrorSources.candidates("tools-debs-v1", "x.deb")
    assertTrue("常规版首个必须是 GitHub 直连: $urls", urls.first().startsWith("https://github.com/"))
    assertTrue("最后一个必须是 Gitee: $urls", urls.last().startsWith(MirrorSources.GITEE_RELEASE_BASE))
    assertTrue("镜像域名 gh-proxy.com 必须出现: $urls", urls.any { it.startsWith("https://gh-proxy.com/") })
    assertTrue("镜像域名 ghproxy.net 必须出现: $urls", urls.any { it.startsWith("https://ghproxy.net/") })
  }

  @Test
  fun cnBuildPutsGiteeFirst() {
    MirrorSources.setCnMirror(true)
    pinProbe(reachable = true)
    val urls = MirrorSources.candidates("tools-debs-v1", "x.deb")
    assertEquals(MirrorSources.GITEE_RELEASE_BASE, urls.first().substringBefore("/tools-debs-v1"))
    assertTrue("镜像域名仍要作为中段兜底: $urls", urls.any { it.startsWith("https://gh-proxy.com/") })
  }

  @Test
  fun directGithubIsSkippedWhenUnreachable() {
    MirrorSources.setCnMirror(false)
    pinProbe(reachable = false)
    val urls = MirrorSources.candidates("jdk-debs-v1", "x.deb")
    assertFalse(
        "直连不可达时不应出现裸 github.com: $urls",
        urls.any { it.startsWith("https://github.com/") })
    assertTrue("镜像域名不依赖直连，必须保留: $urls", urls.any { it.startsWith("https://gh-proxy.com/") })
  }

  @Test
  fun proxyPrefixesWrapTheFullGithubUrl() {
    MirrorSources.setCnMirror(false)
    pinProbe(reachable = true)
    val urls = MirrorSources.candidates("tools-debs-v1", "x.deb")
    val direct = urls.first()
    val wrapped = urls.first { it.startsWith("https://gh-proxy.com/") }
    assertEquals("https://gh-proxy.com/$direct", wrapped)
  }
}
