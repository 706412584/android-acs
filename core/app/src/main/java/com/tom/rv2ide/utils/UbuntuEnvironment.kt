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

import android.content.Context
import com.tom.rv2ide.artificial.agent.AgentToolSettings
import com.tom.rv2ide.proot.ContainerScripts
import com.tom.rv2ide.proot.LinuxContainer
import com.tom.rv2ide.proot.RootfsInstaller
import com.tom.rv2ide.proot.UbuntuBase
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * IDE 里的 Ubuntu（proot）环境：安装、卸载、占用空间、安装基础工具。
 *
 * <p>容器本身的实现在 `:proot` 模块（独立助手也用它），这里只负责 IDE 一侧的事：
 * 下载来源的顺序、日志文案、卸载时把默认后端改回 Termux。
 *
 * <p><b>下载顺序</b>：先试清华、阿里、华为三个 ubuntu-cdimage 镜像（官方原包，国内速度好），
 * 全部失败再用 GitHub 与 Gitee 上的兜底副本，后者沿用 [MirrorSources] 的渠道顺序。
 * 两条路都校验同一个 sha256，内容对不上就不落位。
 *
 * <p><b>所有方法都会读写磁盘或联网，不能在主线程调用。</b>
 */
object UbuntuEnvironment {

  /** shell 后端的 id，与 `UbuntuShellBackend` 一致。 */
  const val BACKEND_ID = "ubuntu"

  /** 兜底副本的 Release tag。GitHub 主仓库与 Gitee 专用仓库同名，资产名逐字一致。 */
  const val RELEASE_TAG = "ubuntu-base-v1"

  /** 兜底副本所在的 Gitee 专用仓库：公共镜像仓库已接近容量上限。 */
  const val GITEE_REPO = "android-acs-ubuntu"

  private const val LABEL = "[Ubuntu]"

  /** 安装基础工具的超时：要下载并解包上百 MB，慢速网络下十几分钟是正常的。 */
  private const val BASE_TOOLS_TIMEOUT_MS = 30 * 60 * 1000L

  /** 解压阶段的状态行最短间隔。解出一万多个文件，逐条报会刷出上百行日志。 */
  private const val STATUS_INTERVAL_MS = 2_000L

  /** 安装、卸载、安装基础工具互斥：两个操作同时改 rootfs 会互相破坏。 */
  private val lock = Any()

  @JvmStatic fun container(context: Context): LinuxContainer = LinuxContainer(context)

  /** 当前安装包里有没有本机架构的 proot。没有时界面显示「当前设备架构不可用」。 */
  @JvmStatic fun isSupported(context: Context): Boolean = container(context).isProotAvailable

  @JvmStatic
  fun isInstalled(context: Context): Boolean =
      container(context).let { it.isProotAvailable && it.isRootfsInstalled }

  /** 本机架构在 Ubuntu 里的叫法，用于界面说明。 */
  @JvmStatic fun ubuntuAbi(context: Context): String = container(context).ubuntuAbi

  /**
   * 下载并安装 Ubuntu rootfs。已安装时直接返回 true。
   *
   * @param onOutput 安装日志，一次一行
   * @return 是否已经装好
   */
  @JvmStatic
  fun install(context: Context, onOutput: (String) -> Unit): Boolean =
      synchronized(lock) {
        val c = container(context)
        if (!c.isProotAvailable) {
          onOutput("$LABEL 当前安装包不含 ${c.ubuntuAbi} 架构的 proot，无法安装。")
          return false
        }
        if (c.isRootfsInstalled) {
          onOutput("$LABEL 已安装 Ubuntu ${UbuntuBase.VERSION}。")
          return true
        }
        val installer = RootfsInstaller(c)
        val status = throttledStatus(onOutput)

        onOutput("$LABEL 下载 Ubuntu ${UbuntuBase.VERSION}（${c.ubuntuAbi}，约 ${sizeHint()}）")
        val error =
            installer.install(
                onProgress = progressReporter(onOutput),
                onStatus = status,
            )
        if (error == null) {
          onOutput("$LABEL 安装完成：${c.rootfs.absolutePath}")
          return true
        }
        onOutput("$LABEL 镜像站安装失败：")
        error.lineSequence().forEach { onOutput("$LABEL   $it") }
        onOutput("$LABEL 改用 GitHub / Gitee 上的兜底副本。")
        return installFromFallback(c, installer, status, onOutput)
      }

  private fun installFromFallback(
      c: LinuxContainer,
      installer: RootfsInstaller,
      status: (String) -> Unit,
      onOutput: (String) -> Unit,
  ): Boolean {
    val abi = c.ubuntuAbi
    val name = UbuntuBase.fileName(abi)
    val archive = File(c.rootfsDir, "fallback-$name")
    try {
      val urls =
          MirrorSources.candidates(RELEASE_TAG, name, MirrorSources.giteeReleaseBase(GITEE_REPO))
      if (!MirrorSources.download(urls, archive, LABEL, onOutput)) {
        onOutput("$LABEL 所有来源都下载失败，请检查网络后重试。")
        return false
      }
      onOutput("$LABEL 校验…")
      val actual = runCatching { RootfsInstaller.sha256(archive) }.getOrDefault("")
      if (actual != UbuntuBase.sha256(abi)) {
        onOutput("$LABEL sha256 不一致（得到 ${actual.take(12)}…），已丢弃。")
        return false
      }
      // 镜像站这次虽然没下成功，apt 软件源仍先写清华；安装基础工具时脚本会逐个换源。
      val aptHost = RootfsInstaller.hostOf(UbuntuBase.CDIMAGE_MIRRORS.first())
      val error = installer.installFromArchive(archive, aptHost, status)
      if (error != null) {
        onOutput("$LABEL 安装失败：$error")
        return false
      }
      onOutput("$LABEL 安装完成：${c.rootfs.absolutePath}")
      return true
    } finally {
      archive.delete()
    }
  }

  /**
   * 在容器里安装常用工具（curl、git、python3-pip 等，见 [ContainerScripts.BASE_PACKAGES]），
   * 并把时区设成和手机一致。
   *
   * @param isCancelled 返回 true 时中止安装
   * @return 是否全部装好
   */
  @JvmStatic
  @JvmOverloads
  fun installBaseTools(
      context: Context,
      onOutput: (String) -> Unit,
      isCancelled: (() -> Boolean)? = null,
  ): Boolean =
      synchronized(lock) {
        val c = container(context)
        if (!c.isProotAvailable || !c.isRootfsInstalled) {
          onOutput("$LABEL Ubuntu 环境未安装。")
          return false
        }
        onOutput("$LABEL 安装基础工具：${ContainerScripts.BASE_PACKAGES}")
        val result =
            c.runScript(
                script = ContainerScripts.INSTALL_BASE_TOOLS,
                aptMirrors = UbuntuBase.CDIMAGE_MIRRORS.map { RootfsInstaller.hostOf(it) },
                timeoutMs = BASE_TOOLS_TIMEOUT_MS,
                isCancelled = isCancelled,
                onOutput = onOutput,
            )
        when {
          result.failure != null -> onOutput("$LABEL ${result.failure}")
          result.cancelled -> onOutput("$LABEL 已取消。")
          result.timedOut -> onOutput("$LABEL 超时（${BASE_TOOLS_TIMEOUT_MS / 60_000} 分钟）。")
          result.exitCode != 0 -> onOutput("$LABEL 安装失败，退出码 ${result.exitCode}。")
        }
        return result.isSuccess
      }

  /**
   * 卸载 Ubuntu 环境。
   *
   * <p>默认后端是 Ubuntu 时改回 Termux：否则下一次 AI 执行命令会报「后端不可用」。
   *
   * @return 成功时为 null；不能卸载时是原因
   */
  @JvmStatic
  fun uninstall(context: Context): String? =
      synchronized(lock) {
        val running = LinuxContainer.activeRunCount
        if (running > 0) {
          return "有 $running 条命令正在 Ubuntu 环境里执行，请等它们结束后再卸载。"
        }
        val c = container(context)
        c.sweepLeftoverProcesses()
        RootfsInstaller(c).uninstall()
        val settings = AgentToolSettings(context)
        if (settings.getShellBackendId() == BACKEND_ID) {
          settings.setShellBackendId("termux")
        }
        return if (c.rootfs.exists()) "部分文件没能删除：${c.rootfs.absolutePath}" else null
      }

  /**
   * rootfs 实际占用的字节数。不跟随符号链接，硬链接只计一次。目录很大，不要在主线程调用。
   */
  @JvmStatic
  fun diskUsageBytes(context: Context): Long {
    val root = container(context).rootfs
    if (!root.exists()) {
      return 0L
    }
    var total = 0L
    val seen = HashSet<Any>()
    try {
      Files.walkFileTree(
          root.toPath(),
          object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
              if (attrs.isRegularFile) {
                val key = attrs.fileKey()
                if (key == null || seen.add(key)) {
                  total += attrs.size()
                }
              }
              return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult =
                FileVisitResult.CONTINUE
          },
      )
    } catch (_: IOException) {
      // 统计中途失败时返回已经数到的部分，界面上只是一个参考值。
    }
    return total
  }

  private fun sizeHint(): String = "35MB"

  /** 下载进度每 10% 报一行。 */
  private fun progressReporter(onOutput: (String) -> Unit): RootfsInstaller.ProgressListener {
    var lastDecile = -1
    return RootfsInstaller.ProgressListener { done, total ->
      if (total > 0) {
        val decile = (done * 10 / total).toInt()
        if (decile != lastDecile) {
          lastDecile = decile
          onOutput(
              "$LABEL ${MirrorSources.sizeText(done)} / ${MirrorSources.sizeText(total)} · ${decile * 10}%")
        }
      }
    }
  }

  /** 解压阶段的状态行按时间节流，其他状态原样输出。 */
  private fun throttledStatus(onOutput: (String) -> Unit): (String) -> Unit {
    var last = 0L
    return { status ->
      val now = System.currentTimeMillis()
      if (!status.startsWith("解压中") || now - last >= STATUS_INTERVAL_MS) {
        last = now
        onOutput("$LABEL $status")
      }
    }
  }
}
