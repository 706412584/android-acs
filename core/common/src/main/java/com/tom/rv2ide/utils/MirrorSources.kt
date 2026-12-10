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
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

/**
 * 组件镜像的多源下载：GitHub 直连 → GitHub 镜像域名 → Gitee，按渠道决定首尾。
 *
 * <p><b>三个源各自的分工</b>：
 *
 * - **GitHub 直连**（`github.com/<owner>/<repo>/releases/download/…`）：不限速、单文件 2GB，
 *   但国内设备常连不上（HTTP/2 握手被打断、TCP 超时）。
 * - **GitHub 镜像域名**：给 GitHub URL 加前缀的转发站（见 [GITHUB_PROXY_PREFIXES]），
 *   在国内多数网络可达——这是应用内更新（[com.tom.rv2ide.utils.UpdateSources]）已验证的
 *   回退路径，组件下载沿用同一条。
 * - **Gitee 镜像**：国内直达，但单附件 100MB（大包切分卷）且限速。
 *
 * <p><b>顺序</b>：常规版 = GitHub 直连 → GitHub 镜像 → Gitee；CN 版 = Gitee → GitHub 镜像 →
 * GitHub 直连（CN 版用户以国内网络为主，Gitee 最稳；镜像域名作中段兜底）。
 *
 * <p><b>GitHub 可达性探测</b>：直连超时很长（30s 级），每装一个组件都先白等一次不可取。
 * [setCnMirror] 之外另提供 [githubReachable]：首次需要时对 `github.com:443` 做一次 2 秒
 * TCP 连通探测并缓存结果（[GITHUB_PROBE_CACHE_MS]），不通就跳过直连、直接从镜像域名开始。
 *
 * <p><b>为什么渠道是运行时注入而不是读 BuildConfig</b>：`CN_MIRROR` 只在 `core/app` 的
 * BuildConfig 里，本模块（`core/common`）看不到。由 [com.tom.rv2ide.app.IDEApplication]
 * 在启动时调 [setCnMirror] 注入；未注入时默认按常规版处理。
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
   * 用同一组（那里是应用内更新 APK 的回退，已实机验证）。
   *
   * <p>`@JvmField`：Java 侧（[com.tom.rv2ide.utils.ReleaseAssets]）以静态字段直接读。
   */
  @JvmField val GITHUB_PROXY_PREFIXES: List<String> =
      listOf("https://gh-proxy.com/", "https://ghproxy.net/")

  private const val CONNECT_TIMEOUT_MS = 15_000
  private const val READ_TIMEOUT_MS = 120_000

  /** GitHub 连通性探测：主机、超时、结果缓存时长。 */
  private const val GITHUB_PROBE_HOST = "github.com"
  private const val GITHUB_PROBE_PORT = 443
  private const val GITHUB_PROBE_TIMEOUT_MS = 2_000
  private const val GITHUB_PROBE_CACHE_MS = 5 * 60 * 1000L

  @Volatile private var cnMirror: Boolean = false

  @Volatile private var githubProbeResult: Boolean? = null
  @Volatile private var githubProbeAt: Long = 0
  private val githubProbeLock = Any()

  /** 由 app 启动时注入渠道；默认 false（常规版，GitHub 优先）。 */
  @JvmStatic
  fun setCnMirror(value: Boolean) {
    cnMirror = value
  }

  /** 当前渠道下 Gitee 是否为主源。 */
  @JvmStatic
  fun prefersGitee(): Boolean = cnMirror

  /**
   * GitHub 直连是否可达（带缓存）。探测失败按不可达处理——宁可多走一次镜像域名，
   * 也不要让用户等 30 秒超时。
   */
  @JvmStatic
  @JvmOverloads
  fun githubReachable(now: Long = System.currentTimeMillis()): Boolean {
    val cached = githubProbeResult
    if (cached != null && now - githubProbeAt < GITHUB_PROBE_CACHE_MS) return cached
    synchronized(githubProbeLock) {
      val again = githubProbeResult
      if (again != null && now - githubProbeAt < GITHUB_PROBE_CACHE_MS) return again
      val reachable =
          try {
            Socket().use { s ->
              s.connect(InetSocketAddress(GITHUB_PROBE_HOST, GITHUB_PROBE_PORT), GITHUB_PROBE_TIMEOUT_MS)
              true
            }
          } catch (_: Exception) {
            false
          }
      githubProbeResult = reachable
      githubProbeAt = now
      return reachable
    }
  }

  /** 测试用：清掉探测缓存。 */
  @JvmStatic
  fun resetProbeCache() {
    githubProbeResult = null
    githubProbeAt = 0
  }

  /**
   * 一个 GitHub Release 资产的候选地址（不含 Gitee）。直连不可达时跳过直连。
   *
   * @param path 相对 [GITHUB_RELEASE_BASE] 的路径，如 `jdk-debs-v1/x.deb`
   */
  @JvmStatic
  fun githubCandidates(path: String): List<String> {
    val direct = "$GITHUB_RELEASE_BASE/$path"
    val out = mutableListOf<String>()
    if (githubReachable()) out += direct
    // 镜像域名以直连 URL 为前缀输入，因此无论直连是否可达都要能拼出来
    out += GITHUB_PROXY_PREFIXES.map { "$it$direct" }
    return out
  }

  /**
   * 一个资产的完整候选列表（主源在前），可直接交给 [download]。
   *
   * @param tag Release 的 tag（如 `tools-debs-v1`）
   * @param fileName 资产名（如 `ripgrep_16.0.0_aarch64.deb`）
   */
  @JvmStatic
  fun candidates(tag: String, fileName: String): List<String> {
    val gitee = "$GITEE_RELEASE_BASE/$tag/$fileName"
    val github = githubCandidates("$tag/$fileName")
    return if (cnMirror) listOf(gitee) + github else github + listOf(gitee)
  }

  /** Gitee/GitHub 两侧 Release 前缀的渠道序（仅两源；供不走镜像域名的调用方使用）。 */
  @JvmStatic
  fun orderedBases(): List<String> {
    val gitee = GITEE_RELEASE_BASE
    val github = GITHUB_RELEASE_BASE
    return if (cnMirror) listOf(gitee, github) else listOf(github, gitee)
  }

  /**
   * 多源下载单个文件到 [dest]（覆盖写）。任一候选成功即返回 true。
   *
   * <p>候选按顺序尝试；一个源失败会删除 [dest] 再试下一个源，全部失败时 [dest] 不存在。
   *
   * @param label 日志前缀（如 `[镜像]`、`[Hermes]`），由各调用方保持原有文案
   * @param append 为 true 时追加写（分卷拼接用），此时 [dest] 之前的内容保留
   */
  @JvmStatic
  fun download(
      urls: List<String>,
      dest: File,
      label: String,
      onOutput: (String) -> Unit,
      append: Boolean = false,
  ): Boolean {
    for (url in urls) {
      if (downloadOne(url, dest, label, onOutput, append)) return true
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
    for (base in partBases()) {
      if (downloadPartsFrom(base, tag, partNames, target, label, onOutput)) return true
      target.delete()
    }
    return false
  }

  /** 分卷候选的「源前缀」列表（镜像域名也作为独立的一层）。 */
  private fun partBases(): List<String> {
    val githubLayer = mutableListOf<String>()
    if (githubReachable()) githubLayer += GITHUB_RELEASE_BASE
    githubLayer += GITHUB_PROXY_PREFIXES.map { "$it$GITHUB_RELEASE_BASE" }
    return if (cnMirror) listOf(GITEE_RELEASE_BASE) + githubLayer else githubLayer + listOf(GITEE_RELEASE_BASE)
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

  /** 单次下载。失败时返回 false，由调用方决定删除与换源。 */
  private fun downloadOne(
      url: String,
      dest: File,
      label: String,
      onOutput: (String) -> Unit,
      append: Boolean,
  ): Boolean {
    var connection: HttpURLConnection? = null
    return try {
      connection = URL(url).openConnection() as HttpURLConnection
      connection.connectTimeout = CONNECT_TIMEOUT_MS
      connection.readTimeout = READ_TIMEOUT_MS
      if (connection.responseCode !in 200..299) {
        onOutput("$label HTTP ${connection.responseCode}：$url")
        return false
      }
      val total = connection.contentLengthLong
      var readTotal = 0L
      var lastPercent = -1
      val buffer = ByteArray(8192)
      connection.inputStream.use { input ->
        FileOutputStream(dest, append).use { output ->
          while (true) {
            val n = input.read(buffer)
            if (n <= 0) break
            output.write(buffer, 0, n)
            readTotal += n
            if (total > 0) {
              val percent = ((readTotal * 100) / total).toInt()
              if (percent / 10 != lastPercent / 10) {
                lastPercent = percent
                onOutput("$label 下载 $percent%")
              }
            }
          }
        }
      }
      dest.isFile && dest.length() > 0L
    } catch (e: Exception) {
      onOutput("$label 下载异常：${e.message}")
      false
    } finally {
      connection?.disconnect()
    }
  }
}
