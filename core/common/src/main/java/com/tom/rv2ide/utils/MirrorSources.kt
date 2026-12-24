/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */

package com.tom.rv2ide.utils

import com.tom.rv2ide.buildinfo.BuildInfo
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * 组件镜像的多源下载：顺序由渠道决定，探测只用来跳过不通的源。
 *
 * <p><b>顺序（产品规则）</b>：
 *
 * - **常规版**：GitHub 直连 → Gitee → GitHub 转发站（[GITHUB_PROXY_PREFIXES]）
 * - **CN 版**：Gitee → GitHub 直连 → GitHub 转发站
 *
 * <p>常规版用户以能用 GitHub 为主，直连失败时先降到 Gitee 兜底，只有 Gitee 也不可用
 * 才尝试 GitHub 转发站；CN 版反过来。
 *
 * <p><b>探测的职责是「跳过」，不是「重排」</b>。常规版在没有代理的网络下 GitHub 直连
 * 往往不通，且失败形态常是「传一点然后停滞」而不是立刻报错——探测不通过就跳过它，
 * 直接试下一个，不让用户去等它超时。
 *
 * <p><b>探测用真实的小文件请求，不用 TCP 握手</b>：握手成功不代表能传数据（同一台设备上
 * `github.com:443` 握手通，实际下载 0 字节）。探测 URL 取各源上几 KB 的文件，读到首字节
 * 即算可达（衡量的是「响应头拿得到」，不是吞吐——吞吐由下载时的 [StallWatch] 兜底），
 * 结果缓存 [PROBE_CACHE_MS]。
 *
 * <p><b>Gitee 恒在候选里</b>，不因单次探测失败被剔除：它是最稳定的源，常规版作为第二顺位
 * 兜底（GitHub 直连失败后先用它），CN 版作为第一顺位。
 *
 * <p><b>停滞/过慢判定</b>由共用的 [StallWatch] 完成（单窗滴速立即放弃 + 连续三窗过慢
 * 45 秒放弃），原因见那边的说明。判定只发生在「读到数据」时；完全静默的连接仍由
 * 各自的读超时兜底。
 *
 * <p><b>为什么渠道是运行时注入而不是读 BuildConfig</b>：`CN_MIRROR` 只在 `core/app` 的
 * BuildConfig 里，本模块（`core/common`）看不到。由 [com.tom.rv2ide.app.IDEApplication]
 * 在启动时调 [setCnMirror] 注入。
 *
 * <p><b>分卷注意</b>：分卷名（`*.part.00`）两侧相同，因此 [downloadParts] 的回退以
 * 「整包」为单位——换源时从头下载全部分卷并覆盖目标文件，不做跨源拼接。
 */
object MirrorSources {
  /** Gitee 镜像仓库的 Release 下载前缀。 */
  const val GITEE_RELEASE_BASE =
    "https://gitee.com/wu-yongchengsvip_admin/android-acs-mirror/releases/download"

  /** GitHub 镜像仓库的 Release 下载前缀（与 [BuildInfo] 的仓库一致）。 */
  val GITHUB_RELEASE_BASE: String =
    "https://${BuildInfo.REPO_HOST}/${BuildInfo.REPO_OWNER}/${BuildInfo.REPO_NAME}/releases/download"

  /**
   * GitHub 转发站前缀：拼在完整 GitHub URL 前面。与 [com.tom.rv2ide.utils.UpdateSources]
   * 用同一组（那里是应用内更新 APK 的回退，拉的是 APK，场景不同）。
   *
   * <p>`@JvmField`：Java 侧（[com.tom.rv2ide.utils.ReleaseAssets]）以静态字段直接读。
   */
  @JvmField val GITHUB_PROXY_PREFIXES: List<String> =
    listOf("https://gh-proxy.com/", "https://ghproxy.net/")

  private const val CONNECT_TIMEOUT_MS = 15_000
  private const val READ_TIMEOUT_MS = 120_000

  /** 下载进度回调的节流步长：每收到这么多字节回调一次 [download] 的 `onProgress`。 */
  private const val PROGRESS_STEP_BYTES = 64L * 1024

  /**
   * 可达性探测用的文件。GitHub 侧用仓库里的更新清单（raw 域名，几 KB，长期存在）；
   * Gitee 侧用它 raw 上的清单文件。
   */
  private const val GITHUB_PROBE_PATH = "updater.json"
  private const val GITEE_PROBE_URL =
    "https://gitee.com/wu-yongchengsvip_admin/android-acs-mirror/raw/master/acs-manifest.json"

  /** 探测：单次超时、结果缓存时长。 */
  private const val PROBE_TIMEOUT_MS = 6_000
  private const val PROBE_CACHE_MS = 5 * 60 * 1000L

  /** 一个源前缀 → 探测耗时（毫秒）；不存在 = 未探测或不可用。 */
  private val probeMs = java.util.concurrent.ConcurrentHashMap<String, Long>()
  private val probeAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
  private val probeLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

  /**
   * 实际执行探测的函数，可替换——单测里换成「按 URL 查表」，避免真的联网。
   * 入参是探测文件的完整地址，返回耗时（毫秒）；不可用返回 null。
   */
  @Volatile private var prober: (String) -> Long? = { url -> realProbe(url) }

  /** 测试用：替换探测实现。传 null 恢复真实探测。 */
  @JvmStatic
  fun setProberForTest(impl: ((String) -> Long?)?) {
    prober = impl ?: { url -> realProbe(url) }
  }

  @Volatile private var cnMirror: Boolean = false

  /** 由 app 启动时注入渠道。 */
  @JvmStatic
  fun setCnMirror(value: Boolean) {
    cnMirror = value
  }

  /** 当前构建是否为 CN 版（CN 版 Gitee 优先，见 [orderedBases]）。 */
  @JvmStatic
  fun prefersGitee(): Boolean = cnMirror

  /** 测试用：清掉所有探测缓存并恢复真实探测。 */
  @JvmStatic
  fun resetProbeCache() {
    probeMs.clear()
    probeAt.clear()
    setProberForTest(null)
  }

  /**
   * 探测某个源前缀的响应情况，返回耗时（毫秒）；不可用返回 null。结果带缓存。
   *
   * <p>通过的标准是「小文件返回了首字节」，不是「连得上」——实机见过 `github.com:443`
   * 握手成功但实际下载 0 字节。它衡量 TTFB 而非吞吐；「首字节之后滴速」的源也会
   * 通过探测，由下载阶段的 [StallWatch] 换掉。
   *
   * @param probeUrl 该源上一个几 KB 的文件的完整地址
   */
  @JvmStatic
  @JvmOverloads
  fun probe(
    prefix: String,
    probeUrl: String,
    now: Long = System.currentTimeMillis(),
  ): Long? {
    val cachedAt = probeAt[prefix]
    if (cachedAt != null && now - cachedAt < PROBE_CACHE_MS) return probeMs[prefix]
    synchronized(probeLocks.getOrPut(prefix) { Any() }) {
      val againAt = probeAt[prefix]
      if (againAt != null && now - againAt < PROBE_CACHE_MS) return probeMs[prefix]
      val elapsed = prober(probeUrl)
      if (elapsed != null) probeMs[prefix] = elapsed else probeMs.remove(prefix)
      probeAt[prefix] = now
      return elapsed
    }
  }

  /** 真实探测：GET 小文件并读到首字节，返回耗时；失败返回 null。 */
  private fun realProbe(probeUrl: String): Long? =
    try {
      val start = System.currentTimeMillis()
      val connection = URL(probeUrl).openConnection() as HttpURLConnection
      try {
        connection.connectTimeout = PROBE_TIMEOUT_MS
        connection.readTimeout = PROBE_TIMEOUT_MS
        val ok = connection.responseCode in 200..299 && connection.inputStream.use { it.read() != -1 }
        if (ok) System.currentTimeMillis() - start else null
      } finally {
        connection.disconnect()
      }
    } catch (_: Exception) {
      null
    }

  private fun githubProbeUrl(prefix: String): String {
    // 直连用 raw 域名探测（Release 下载会 302 到 objects.githubusercontent.com，
    // 那一跳无法用小文件单独验证）；转发站同样包住这个 raw 地址。
    val raw = "https://raw.githubusercontent.com/${BuildInfo.REPO_OWNER}/${BuildInfo.REPO_NAME}/refs/heads/dev/$GITHUB_PROBE_PATH"
    return "$prefix$raw"
  }

  /**
   * 各源前缀的尝试顺序，只含探测通过的。
   *
   * <p><b>顺序由渠道决定</b>（产品规则，不按实测速度调整）：
   *
   * - **常规版**：GitHub 直连 → Gitee → GitHub 转发站
   * - **CN 版**：Gitee → GitHub 直连 → GitHub 转发站
   *
   * <p><b>探测的作用是跳过不通的源，而不是重排顺序</b>。常规版在没有代理的网络下
   * GitHub 直连往往不通；探测不通过就跳过它，直接试下一个，不让用户去等它超时。
   * 探测不通过的源不进候选：它的失败形态常是「传一点然后停滞」。
   *
   * <p>Gitee 即使这次探测失败也保留在候选里：它是最稳定的源，常规版作为第二顺位
   * （排在转发站之前），CN 版作为第一顺位。
   *
   * @param giteeBase Gitee 一侧的 Release 下载前缀。默认是公共镜像仓库；放不下的大资产
   *   放在专用仓库时传 [giteeReleaseBase] 的结果。GitHub 一侧始终是主仓库
   */
  @JvmStatic
  @JvmOverloads
  fun orderedBases(giteeBase: String = GITEE_RELEASE_BASE): List<String> {
    val githubDirect = mutableListOf<String>()
    if (probe(GITHUB_RELEASE_BASE, githubProbeUrl("")) != null) {
      githubDirect += GITHUB_RELEASE_BASE
    }
    val proxies = mutableListOf<String>()
    for (p in GITHUB_PROXY_PREFIXES) {
      val base = "$p$GITHUB_RELEASE_BASE"
      if (probe(base, githubProbeUrl(p)) != null) proxies += base
    }
    val giteeLayer = listOf(giteeBase)
    return if (cnMirror) {
      giteeLayer + githubDirect + proxies
    } else {
      githubDirect + giteeLayer + proxies
    }
  }

  /**
   * 一个资产的完整候选地址（按渠道顺序），可直接交给 [download]。
   *
   * @param tag Release 的 tag（如 `tools-debs-v1`）
   * @param fileName 资产名（如 `ripgrep_16.0.0_aarch64.deb`）
   */
  @JvmStatic
  fun candidates(
    tag: String,
    fileName: String,
  ): List<String> = candidates(tag, fileName, GITEE_RELEASE_BASE)

  /**
   * 同 [candidates]，但 Gitee 一侧用指定的仓库。
   *
   * <p><b>为什么需要</b>：Gitee 仓库有容量上限，公共镜像仓库已接近用满，几十 MB 的资产
   * （例如 Ubuntu rootfs）放在专用仓库。GitHub 没有这个限制，仍放主仓库，tag 与资产名
   * 两边逐字一致。
   *
   * @param giteeBase Gitee 仓库的 Release 下载前缀，用 [giteeReleaseBase] 生成
   */
  @JvmStatic
  fun candidates(
    tag: String,
    fileName: String,
    giteeBase: String,
  ): List<String> {
    val path = "$tag/$fileName"
    return orderedBases(giteeBase).map { "$it/$path" }
  }

  /**
   * 任意仓库对的资产候选地址：渠道顺序仍由 [prefersGitee] 决定，但不做可达性探测。
   *
   * <p>用于插件市场这类**独立仓库**的 Release：GitHub 与 Gitee 的仓库名可以不同，
   * 资产名两边必须逐字一致。下载失败换源由 [download] 的 StallWatch/换源逻辑兜底，
   * 因此这里不需要也不应该复用主仓库的探测文件。
   *
   * @param githubBase GitHub Release 下载前缀（如 `https://github.com/<owner>/<repo>/releases/download`）
   * @param giteeBase Gitee Release 下载前缀（用 [giteeReleaseBase] 生成）
   */
  @JvmStatic
  fun candidatesForRepo(
    githubBase: String,
    giteeBase: String,
    tag: String,
    fileName: String,
  ): List<String> {
    val path = "$tag/$fileName"
    val github = "$githubBase/$path"
    val gitee = "$giteeBase/$path"
    val proxies = GITHUB_PROXY_PREFIXES.map { "$it$github" }
    return if (prefersGitee()) {
      listOf(gitee, github) + proxies
    } else {
      listOf(github, gitee) + proxies
    }
  }

  /** Gitee 上 [GITEE_OWNER_URL] 名下某个仓库的 Release 下载前缀。 */
  @JvmStatic
  fun giteeReleaseBase(repo: String): String = "$GITEE_OWNER_URL/$repo/releases/download"

  /** 镜像仓库所属的 Gitee 账号主页。 */
  const val GITEE_OWNER_URL = "https://gitee.com/wu-yongchengsvip_admin"

  /** 从候选地址里取出主机名，用于日志（让用户看得出正在试哪个源）。 */
  private fun hostOf(url: String): String =
    try {
      URL(url).host
    } catch (_: Exception) {
      url.take(40)
    }

  /**
   * 多源下载单个文件到 [dest]（覆盖写）。任一候选成功即返回 true。
   *
   * <p>候选按顺序尝试；一个源失败会删除 [dest] 再试下一个源，全部失败时 [dest] 不存在。
   *
   * <p><b>注意</b>：失败删除会连 [dest] 里之前的内容一起删掉，与「追加写」的语义
   * 矛盾，因此这里**不支持** append——需要分卷拼接的调用方（JDK/Hermes 等）用
   * [downloadParts]，它以整包为单位换源。
   *
   * @param label 日志前缀（如 `[镜像]`、`[Hermes]`），由各调用方保持原有文案
   */
  @JvmStatic
  fun download(
    urls: List<String>,
    dest: File,
    label: String,
    onOutput: (String) -> Unit,
  ): Boolean = download(urls, dest, label, onOutput) { _, _ -> }

  /**
   * 同 [download]，并在读取过程中回调下载进度。
   *
   * @param onProgress `(已下载字节, 总字节)`；服务器未给出总大小时第二项为 -1。
   *   每累积 [PROGRESS_STEP_BYTES] 回调一次，成功结束时会再回调一次最终值。
   */
  @JvmStatic
  fun download(
    urls: List<String>,
    dest: File,
    label: String,
    onOutput: (String) -> Unit,
    onProgress: (downloaded: Long, total: Long) -> Unit,
  ): Boolean {
    for (url in urls) {
      if (downloadOne(url, dest, label, onOutput, append = false, onProgress = onProgress)) {
        return true
      }
      dest.delete()
    }
    return false
  }

  /**
   * 下载分卷并顺序拼接为 [target]；失败时换源重下（以整包为单位，见类注释）。
   *
   * @param partNames 分卷文件名，按拼接顺序
   * @return 全部分卷下载并拼接成功
   */
  @JvmStatic
  fun downloadParts(
    tag: String,
    partNames: List<String>,
    target: File,
    label: String,
    onOutput: (String) -> Unit,
  ): Boolean {
    // 每个源开头清掉上一源的半成品，避免追加写把两个源的内容拼在一起
    for (base in orderedBases()) {
      target.delete()
      if (downloadPartsFrom(base, tag, partNames, target, label, onOutput)) return true
    }
    target.delete()
    return false
  }

  private fun downloadPartsFrom(
    base: String,
    tag: String,
    partNames: List<String>,
    target: File,
    label: String,
    onOutput: (String) -> Unit,
  ): Boolean {
    for ((index, name) in partNames.withIndex()) {
      val partLabel = "$label 第 ${index + 1}/${partNames.size} 卷"
      val url = "$base/$tag/$name"
      // 第 1 卷覆盖写，其余追加——同一源内顺序拼接
      if (!downloadOne(url, target, partLabel, onOutput, append = index > 0)) return false
    }
    return target.isFile && target.length() > 0L
  }

  /**
   * 单次下载。失败时返回 false，由调用方决定删除与换源。
   *
   * <p><b>停滞/过慢判定</b>交给 [StallWatch]：滴速（单窗 <200KB）立即放弃；爬行源
   * （36KB/s 一类，2026-12-11 黑鲨装 JDK 25 实测）由连续三窗过慢（45 秒 <1.8MB）兜住。
   * 判定只发生在读到数据时，完全静默的连接由 [READ_TIMEOUT_MS] 兜底。
   */
  private fun downloadOne(
    url: String,
    dest: File,
    label: String,
    onOutput: (String) -> Unit,
    append: Boolean,
    onProgress: ((Long, Long) -> Unit)? = null,
  ): Boolean {
    var connection: HttpURLConnection? = null
    val host = hostOf(url)
    val fileName = url.substringAfterLast('/')
    val connectStart = System.currentTimeMillis()
    // 开始就写明源与文件：成功的那次也要留下记录，否则日志里只有失败换源的行，
    // 无法正面确认文件是从哪个源下载的。
    onOutput("$label 连接 $host …")
    return try {
      connection = URL(url).openConnection() as HttpURLConnection
      connection.connectTimeout = CONNECT_TIMEOUT_MS
      connection.readTimeout = READ_TIMEOUT_MS
      if (connection.responseCode !in 200..299) {
        onOutput("$label HTTP ${connection.responseCode}（源：$host）")
        return false
      }
      val total = connection.contentLengthLong // 服务器未给出时为 -1
      val start = System.currentTimeMillis()
      onOutput("$label $fileName · ${sizeText(total)} · 源：$host · 响应 ${start - connectStart}ms")
      var readTotal = 0L
      var lastPercent = -1
      var lastProgressAt = 0L
      val stall = StallWatch()
      stall.start()
      val buffer = ByteArray(8192)
      connection.inputStream.use { input ->
        FileOutputStream(dest, append).use { output ->
          while (true) {
            val n = input.read(buffer)
            if (n <= 0) break
            output.write(buffer, 0, n)
            readTotal += n
            stall.advance(n)?.let { throw IOException("$it，源：$host") }
            if (onProgress != null && readTotal - lastProgressAt >= PROGRESS_STEP_BYTES) {
              lastProgressAt = readTotal
              onProgress(readTotal, total)
            }
            if (total > 0) {
              val percent = ((readTotal * 100) / total).toInt()
              if (percent / 10 != lastPercent / 10) {
                lastPercent = percent
                val elapsedSec = (System.currentTimeMillis() - start).coerceAtLeast(1) / 1000.0
                val speed = readTotal / elapsedSec
                val remainSec =
                  if (speed > 0) ((total - readTotal) / speed).toLong() else -1L
                onOutput(
                  "$label ${sizeText(readTotal)} / ${sizeText(total)} · $percent% · ${sizeText(speed.toLong())}/s" +
                    if (remainSec >= 0) " · 剩余约 ${durationText(remainSec)}" else "",
                )
              }
            }
          }
        }
      }
      // 服务器给了大小但没收全：按失败处理，交给调用方换源（内容不完整，校验也不会通过）。
      // 放在「下载完成」行之前，避免日志先宣布成功又自相矛盾地失败。
      if (total > 0 && readTotal != total) {
        onOutput("$label 收到的字节数与服务器声明的不一致（${sizeText(readTotal)} / ${sizeText(total)}，源：$host）")
        return false
      }
      // 本卷至少收到 1 字节才算成功：追加模式下 dest.length() 恒大于 0（前面卷的内容
      // 还在），不能作为「这一卷传完了」的证据。
      if (readTotal <= 0L) {
        onOutput("$label 本卷未收到任何数据（源：$host）")
        return false
      }
      val elapsedSec = (System.currentTimeMillis() - start).coerceAtLeast(1) / 1000.0
      onOutput(
        "$label $fileName 下载完成 · ${sizeText(readTotal)} · 用时 ${durationText(elapsedSec.toLong())} · " +
          "平均 ${sizeText((readTotal / elapsedSec).toLong())}/s · 源：$host",
      )
      onProgress?.invoke(readTotal, total)
      true
    } catch (e: Exception) {
      onOutput("$label 下载失败，换下一个源（源：$host）：${e.message}")
      false
    } finally {
      connection?.disconnect()
    }
  }

  /** 字节数写成用户易读的形式：不足 1MB 用 KB（保留一位小数），否则用 MB/GB。 */
  @JvmStatic fun sizeText(bytes: Long): String =
    when {
      bytes < 0 -> "大小未知"
      bytes < 1024 -> "$bytes B"
      bytes < 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
      bytes < 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1024.0 / 1024)
      else -> String.format(java.util.Locale.US, "%.2f GB", bytes / 1024.0 / 1024 / 1024)
    }

  /** 秒数写成「x 分 y 秒」或「y 秒」。 */
  @JvmStatic fun durationText(seconds: Long): String = if (seconds < 60) "$seconds 秒" else "${seconds / 60} 分 ${seconds % 60} 秒"
}
