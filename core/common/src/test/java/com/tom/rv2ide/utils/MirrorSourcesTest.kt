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
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket

/**
 * [MirrorSources] 的候选顺序：由渠道决定，探测只用来跳过不通的源。
 *
 * <p>回归的实机问题（2026-12-11，黑鲨）：早先用 TCP 握手判断 GitHub 可达，握手成功
 * 但实际下载 0 字节，用户要等它超时才回退。现在探测读真实的小文件，不通就跳过。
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
   * 按源前缀指定是否可用；未列出的源视为不可用。
   *
   * <p>必须按前缀匹配：转发站的探测地址形如
   * `https://gh-proxy.com/https://raw.githubusercontent.com/…`，同时包含转发站和 raw 域名，
   * 用 contains 会把两个源混在一起。
   */
  private fun available(vararg prefixes: String) {
    MirrorSources.setProberForTest { url -> if (prefixes.any { url.startsWith(it) }) 500L else null }
  }

  private fun host(url: String) = url.removePrefix("https://").substringBefore('/')

  @Test
  fun regularBuildTriesGithubThenGiteeThenProxies() {
    available("https://gitee.com/", "https://raw.githubusercontent.com/", "https://gh-proxy.com/", "https://ghproxy.net/")
    MirrorSources.setCnMirror(false)

    val urls = MirrorSources.candidates("tools-debs-v1", "x.deb")
    assertEquals(
      listOf("github.com", "gitee.com", "gh-proxy.com", "ghproxy.net"),
      urls.map { host(it) },
    )
  }

  @Test
  fun cnBuildTriesGiteeThenGithubThenProxies() {
    available("https://gitee.com/", "https://raw.githubusercontent.com/", "https://gh-proxy.com/", "https://ghproxy.net/")
    MirrorSources.setCnMirror(true)

    val urls = MirrorSources.candidates("tools-debs-v1", "x.deb")
    assertEquals(
      listOf("gitee.com", "github.com", "gh-proxy.com", "ghproxy.net"),
      urls.map { host(it) },
    )
  }

  @Test
  fun arbitraryRepoUsesSameChannelOrderWithoutProbing() {
    MirrorSources.setCnMirror(false)
    val githubBase = "https://github.com/o/r/releases/download"
    val giteeBase = "https://gitee.com/g/r/releases/download"
    assertEquals(
      listOf("github.com", "gitee.com", "gh-proxy.com", "ghproxy.net"),
      MirrorSources.candidatesForRepo(githubBase, giteeBase, "plugins-v1", "x.cgp").map { host(it) },
    )

    MirrorSources.setCnMirror(true)
    assertEquals(
      listOf("gitee.com", "github.com", "gh-proxy.com", "ghproxy.net"),
      MirrorSources.candidatesForRepo(githubBase, giteeBase, "plugins-v1", "x.cgp").map { host(it) },
    )
  }

  /** 实机「不挂代理」：GitHub 直连与转发站都不通，只剩 Gitee，不该让用户去等它们超时。 */
  @Test
  fun unreachableGithubSourcesAreSkipped() {
    available("https://gitee.com/")

    val urls = MirrorSources.candidates("jdk-debs-v1", "x.deb")
    assertEquals(listOf("$gitee/jdk-debs-v1/x.deb"), urls)
  }

  /** 直连不通但 Gitee 与转发站通：常规版先试 Gitee，转发站排最后。 */
  @Test
  fun giteeIsTriedBeforeProxyWhenDirectGithubIsDown() {
    available("https://gitee.com/", "https://gh-proxy.com/")

    val urls = MirrorSources.candidates("tools-debs-v1", "x.deb").map { host(it) }
    assertEquals(listOf("gitee.com", "gh-proxy.com"), urls)
  }

  /** Gitee 是最稳定的源：探测失败也保留在候选里，且仍在转发站之前。 */
  @Test
  fun giteeIsKeptEvenWhenItsProbeFailsAndStaysBeforeProxy() {
    available("https://gh-proxy.com/")

    val bases = MirrorSources.orderedBases()
    assertEquals(gitee, bases.first())
    assertEquals("https://gh-proxy.com/", bases.last().removeSuffix(github))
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

  @Test
  fun orderedBasesMatchesCandidatesOrder() {
    available("https://gitee.com/", "https://raw.githubusercontent.com/")
    val bases = MirrorSources.orderedBases()
    val urls = MirrorSources.candidates("t", "f")
    assertEquals(bases.map { "$it/t/f" }, urls)
    assertFalse(urls.isEmpty())
  }

  // ---------- 指定 Gitee 仓库 ----------

  private val ubuntuGitee = MirrorSources.giteeReleaseBase("android-acs-ubuntu")

  @Test
  fun giteeReleaseBaseFollowsOwnerLayout() {
    assertEquals(
      "https://gitee.com/wu-yongchengsvip_admin/android-acs-ubuntu/releases/download",
      ubuntuGitee,
    )
    // 与公共镜像仓库的写法一致，避免两处各拼一套。
    assertEquals(gitee, MirrorSources.giteeReleaseBase("android-acs-mirror"))
  }

  @Test
  fun customGiteeRepoReplacesOnlyGiteeSide() {
    available("https://gitee.com/", "https://raw.githubusercontent.com/", "https://gh-proxy.com/")
    MirrorSources.setCnMirror(false)

    val urls = MirrorSources.candidates("ubuntu-base-v1", "r.tar.gz", ubuntuGitee)
    assertEquals(
      listOf(
        "$github/ubuntu-base-v1/r.tar.gz",
        "$ubuntuGitee/ubuntu-base-v1/r.tar.gz",
        "https://gh-proxy.com/$github/ubuntu-base-v1/r.tar.gz",
      ),
      urls,
    )
    assertTrue(urls.none { it.startsWith(gitee) })
  }

  @Test
  fun customGiteeRepoFollowsCnOrder() {
    available("https://raw.githubusercontent.com/")
    MirrorSources.setCnMirror(true)

    val urls = MirrorSources.candidates("ubuntu-base-v1", "r.tar.gz", ubuntuGitee)
    assertEquals(
      listOf("$ubuntuGitee/ubuntu-base-v1/r.tar.gz", "$github/ubuntu-base-v1/r.tar.gz"),
      urls,
    )
  }

  @Test
  fun twoArgCandidatesStillUsePublicMirror() {
    available("https://gitee.com/")
    assertEquals(
      MirrorSources.candidates("t", "f", gitee),
      MirrorSources.candidates("t", "f"),
    )
  }

  // ---------- 下载进度回调 ----------

  @Test
  fun downloadReportsProgressAndFinalTotal() {
    val payload = ByteArray(200 * 1024) { (it % 251).toByte() }
    val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    val worker =
      Thread {
        server.accept().use { socket ->
          val input = socket.getInputStream().bufferedReader()
          while (true) {
            val line = input.readLine() ?: break
            if (line.isEmpty()) break
          }
          val header =
            "HTTP/1.1 200 OK\r\n" +
              "Content-Length: ${payload.size}\r\n" +
              "Content-Type: application/octet-stream\r\n" +
              "Connection: close\r\n\r\n"
          val output = socket.getOutputStream()
          output.write(header.toByteArray(Charsets.US_ASCII))
          output.write(payload)
          output.flush()
        }
      }
    worker.isDaemon = true
    worker.start()
    val dest = File.createTempFile("mirror-progress-", ".cgp")
    try {
      val url = "http://127.0.0.1:${server.localPort}/plugin.cgp"
      val events = mutableListOf<Pair<Long, Long>>()
      val ok =
        MirrorSources.download(listOf(url), dest, "[test]", {}) { downloaded, total ->
          events.add(downloaded to total)
        }
      assertTrue(ok)
      assertEquals(payload.size.toLong(), dest.length())
      assertTrue("进度应多次回调", events.size > 1)
      assertTrue("已下载字节应递增", events.zipWithNext().all { (a, b) -> b.first > a.first })
      assertEquals(payload.size.toLong() to payload.size.toLong(), events.last())
      worker.join(5_000)
    } finally {
      dest.delete()
      runCatching { server.close() }
    }
  }
}
