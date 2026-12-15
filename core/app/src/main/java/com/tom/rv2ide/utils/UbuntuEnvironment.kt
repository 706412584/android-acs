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
import com.tom.rv2ide.proot.DpkgStatus
import com.tom.rv2ide.proot.LinuxContainer
import com.tom.rv2ide.proot.RootfsInstaller
import com.tom.rv2ide.proot.UbuntuBase
import com.tom.rv2ide.ubuntu.UbuntuComponent
import com.tom.rv2ide.ubuntu.UbuntuComponentCatalog
import com.tom.rv2ide.ubuntu.UbuntuShell
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * IDE 里的 Ubuntu（proot）环境：安装、卸载、占用空间、安装基础工具。
 *
 * <p>容器本身的实现在 `:proot` 模块（独立助手也用它），这里只负责 IDE 一侧的事：
 * 下载来源的顺序、日志文案、卸载时把默认后端改回 Termux。
 *
 * <p><b>下载顺序</b>：由 [UbuntuMirrorConfig] 决定（auto 时先试清华、阿里、华为三个
 * ubuntu-cdimage 镜像；也可指定某一镜像或只走 GitHub/Gitee 兜底副本）。下载前先检查
 * 离线缓存 `linux/cache/<abi>/<sha>.tar.gz`；所有来源都校验同一个 sha256，内容对不上
 * 就不落位。所有网络操作受 [UbuntuNetworkPolicy] 约束，安装记录写入 [UbuntuAuditLog]。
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

  /** 安装时预留的额外空间检查量。 */
  private const val INSTALL_EXTRA_BYTES = 150L * 1024 * 1024

  /** 与快照/克隆/OCI 等 rootfs 操作共用同一把锁，避免并发替换/打包半成品。 */
  private val lock = UbuntuFs.lock

  /** 使用当前激活的 rootfs（目录名）和 noSeccomp 设置创建容器。 */
  @JvmStatic fun container(context: Context): LinuxContainer = UbuntuRootfsRegistry.container(context)

  /** 当前安装包里有没有本机架构的 proot。没有时界面显示「当前设备架构不可用」。 */
  @JvmStatic fun isSupported(context: Context): Boolean = container(context).isProotAvailable

  @JvmStatic
  fun isInstalled(context: Context): Boolean =
      container(context).let { it.isProotAvailable && it.isRootfsInstalled }

  /** 本机架构在 Ubuntu 里的叫法，用于界面说明。 */
  @JvmStatic fun ubuntuAbi(context: Context): String = container(context).ubuntuAbi

  /** 离线缓存文件路径 `filesDir/linux/cache/<abi>/<sha>.tar.gz`。 */
  @JvmStatic
  fun offlineCacheFile(context: Context): File =
      UbuntuMirrorConfig.offlineCacheFile(context, container(context).ubuntuAbi)

  /** 离线缓存文件路径字符串（界面展示用）。 */
  @JvmStatic fun offlineCachePath(context: Context): String = offlineCacheFile(context).absolutePath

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
          val msg = "$LABEL 当前安装包不含 ${c.ubuntuAbi} 架构的 proot，无法安装。"
          onOutput(msg)
          UbuntuAuditLog.record(context, "ubuntu_install", "proot unavailable", false)
          return false
        }
        if (c.isRootfsInstalled) {
          onOutput("$LABEL 已安装 Ubuntu ${UbuntuBase.VERSION}。")
          UbuntuAuditLog.record(context, "ubuntu_install", "already installed", true)
          return true
        }
        val abi = c.ubuntuAbi
        val expectedSha = UbuntuBase.sha256(abi)
        val aptHost = RootfsInstaller.hostOf(UbuntuBase.CDIMAGE_MIRRORS.first())
        val installer = RootfsInstaller(c)
        val status = throttledStatus(onOutput)
        val progress = progressReporter(onOutput)

        if (UbuntuStorageManager.isOverQuota(context, INSTALL_EXTRA_BYTES)) {
          val msg = "$LABEL 存储空间超过配额，请先清理或调整配额后再安装。"
          onOutput(msg)
          UbuntuAuditLog.record(context, "ubuntu_install", "over storage quota", false)
          return false
        }

        // 1) 优先使用离线缓存（无需网络）
        val cacheFile = UbuntuMirrorConfig.offlineCacheFile(context, abi)
        if (cacheFile.isFile && cacheFile.length() > 0L) {
          onOutput("$LABEL 发现离线缓存：${cacheFile.absolutePath}，校验…")
          val actual = runCatching { RootfsInstaller.sha256(cacheFile) }.getOrDefault("")
          if (actual == expectedSha) {
            onOutput("$LABEL 使用离线缓存安装 Ubuntu ${UbuntuBase.VERSION}…")
            val error = installer.installFromArchive(cacheFile, aptHost, status, true)
            if (error == null) {
              onOutput("$LABEL 安装完成：${c.rootfs.absolutePath}")
              UbuntuAuditLog.record(context, "ubuntu_install", "offline cache: ${cacheFile.name}", true)
              return true
            }
            onOutput("$LABEL 离线缓存安装失败：$error，已丢弃。")
            cacheFile.delete()
          } else {
            onOutput("$LABEL 离线缓存 sha256 不一致（得到 ${actual.take(12)}…），已丢弃。")
            cacheFile.delete()
          }
        }

        // 2) 网络策略检查（访问任何网络源之前）
        try {
          UbuntuNetworkPolicy.requireNetwork(context, "安装 Ubuntu 镜像")
        } catch (e: IOException) {
          val msg = "$LABEL ${e.message}"
          onOutput(msg)
          UbuntuAuditLog.record(context, "ubuntu_install", e.message ?: "blocked by policy", false)
          return false
        }

        val mirrorMode = UbuntuMirrorConfig.mirrorMode(context)
        val failures = ArrayList<String>()
        val linuxDir = UbuntuRootfsRegistry.linuxDir(context)
        val workingArchive = File(linuxDir, ".ubuntu-download-${System.nanoTime()}.tar.gz")
        try {
          // 3) Ubuntu cdimage 镜像（顺序由镜像模式决定）
          val sources = UbuntuMirrorConfig.cdimageSources(abi, context)
          if (sources.isEmpty()) {
            onOutput("$LABEL 镜像模式为 $mirrorMode，跳过 cdimage 镜像站。")
          } else {
            onOutput(
                "$LABEL 下载 Ubuntu ${UbuntuBase.VERSION}（${c.ubuntuAbi}，约 ${sizeHint()}，模式 $mirrorMode）")
            for (source in sources) {
              val host = RootfsInstaller.hostOf(source.url)
              onOutput("$LABEL 尝试镜像站 $host…")
              val error =
                  installFromSource(
                      installer = installer,
                      url = source.url,
                      expectedSha = source.sha256,
                      aptMirrorHost = source.aptMirrorHost,
                      archiveFile = workingArchive,
                      cacheFile = cacheFile,
                      progress = progress,
                      status = status,
                      onOutput = onOutput,
                  )
              if (error == null) {
                onOutput("$LABEL 安装完成：${c.rootfs.absolutePath}")
                UbuntuAuditLog.record(
                    context, "ubuntu_install", "installed from $host (mode=$mirrorMode)", true)
                return true
              }
              val line = "$host：$error"
              failures += line
              onOutput("$LABEL   $line")
            }
            onOutput("$LABEL 镜像站安装失败。")
          }

          // 4) GitHub / Gitee 兜底副本
          onOutput("$LABEL 改用 GitHub / Gitee 上的兜底副本。")
          val name = UbuntuBase.fileName(abi)
          val urls =
              MirrorSources.candidates(RELEASE_TAG, name, MirrorSources.giteeReleaseBase(GITEE_REPO))
          val fallbackAptHost =
              UbuntuMirrorConfig.aptMirrorHosts(context).firstOrNull() ?: aptHost
          for (url in urls) {
            val host = RootfsInstaller.hostOf(url)
            onOutput("$LABEL 尝试兜底来源 $host…")
            val error =
                installFromSource(
                    installer = installer,
                    url = url,
                    expectedSha = expectedSha,
                    aptMirrorHost = fallbackAptHost,
                    archiveFile = workingArchive,
                    cacheFile = cacheFile,
                    progress = progress,
                    status = status,
                    onOutput = onOutput,
                )
            if (error == null) {
              onOutput("$LABEL 安装完成：${c.rootfs.absolutePath}")
              UbuntuAuditLog.record(context, "ubuntu_install", "installed from fallback $host", true)
              return true
            }
            val line = "$host：$error"
            failures += line
            onOutput("$LABEL   $line")
          }
          onOutput("$LABEL 所有来源都下载失败，请检查网络后重试。")
          UbuntuAuditLog.record(
              context,
              "ubuntu_install",
              "all sources failed: ${failures.joinToString("; ").take(1500)}",
              false,
          )
          return false
        } finally {
          workingArchive.delete()
        }
      }

  /**
   * 从本地归档安装 Ubuntu rootfs（先校验 sha256 与 Ubuntu 布局，并写入离线缓存）。
   *
   * @return 是否安装成功
   */
  @JvmStatic
  @JvmOverloads
  fun installFromLocalArchive(
      context: Context,
      archive: File,
      onOutput: (String) -> Unit = {},
  ): Boolean =
      synchronized(lock) {
        val c = container(context)
        if (!c.isProotAvailable) {
          onOutput("$LABEL 当前安装包不含 ${c.ubuntuAbi} 架构的 proot，无法安装。")
          UbuntuAuditLog.record(context, "ubuntu_install_local", "proot unavailable", false)
          return false
        }
        if (!archive.isFile || !archive.canRead()) {
          onOutput("$LABEL 本地镜像文件不存在或不可读：${archive.absolutePath}")
          UbuntuAuditLog.record(context, "ubuntu_install_local", "archive missing", false)
          return false
        }
        val abi = c.ubuntuAbi
        val expectedSha = UbuntuBase.sha256(abi)
        val actual = runCatching { RootfsInstaller.sha256(archive) }.getOrDefault("")
        if (actual != expectedSha) {
          onOutput("$LABEL sha256 不一致（得到 ${actual.take(12)}…），不是可信的 Ubuntu 镜像。")
          UbuntuAuditLog.record(context, "ubuntu_install_local", "sha256 mismatch: $actual", false)
          return false
        }
        if (UbuntuStorageManager.isOverQuota(context, INSTALL_EXTRA_BYTES)) {
          onOutput("$LABEL 存储空间超过配额，请先清理或调整配额后再安装。")
          UbuntuAuditLog.record(context, "ubuntu_install_local", "over storage quota", false)
          return false
        }
        val installer = RootfsInstaller(c)
        val status = throttledStatus(onOutput)
        onOutput("$LABEL 校验通过，开始安装本地 Ubuntu 镜像…")
        val error =
            installer.installFromArchive(
                archive, RootfsInstaller.hostOf(UbuntuBase.CDIMAGE_MIRRORS.first()), status, true)
        if (error != null) {
          onOutput("$LABEL 安装失败：$error")
          UbuntuAuditLog.record(context, "ubuntu_install_local", "failed: $error", false)
          return false
        }
        val cacheFile = UbuntuMirrorConfig.offlineCacheFile(context, abi)
        saveToOfflineCache(archive, cacheFile, onOutput)
        onOutput("$LABEL 安装完成：${c.rootfs.absolutePath}")
        UbuntuAuditLog.record(context, "ubuntu_install_local", archive.name, true)
        true
      }

  /**
   * 拉取 OCI/Docker 镜像并导入为指定的 rootfs 目录（会注册到 [UbuntuRootfsRegistry]）。
   *
   * @return 是否导入成功
   */
  @JvmStatic
  @JvmOverloads
  fun importOciImage(
      context: Context,
      imageRef: String,
      targetRootfsName: String,
      onOutput: (String) -> Unit = {},
  ): Boolean =
      synchronized(lock) {
        onOutput("$LABEL 导入 OCI 镜像：$imageRef -> $targetRootfsName")
        val error = OciImagePuller.pull(context, imageRef, targetRootfsName, onOutput)
        if (error != null) {
          onOutput("$LABEL 镜像导入失败：$error")
          UbuntuAuditLog.record(
              context, "ubuntu_oci_import", "$imageRef -> $targetRootfsName failed: $error", false)
          return false
        }
        UbuntuAuditLog.record(context, "ubuntu_oci_import", "$imageRef -> $targetRootfsName", true)
        true
      }

  private fun installFromSource(
      installer: RootfsInstaller,
      url: String,
      expectedSha: String,
      aptMirrorHost: String?,
      archiveFile: File,
      cacheFile: File?,
      progress: RootfsInstaller.ProgressListener,
      status: (String) -> Unit,
      onOutput: (String) -> Unit,
  ): String? {
    return try {
      archiveFile.parentFile?.mkdirs()
      archiveFile.delete()
      downloadUrl(url, archiveFile, progress)
      onOutput("$LABEL 校验…")
      val actual = runCatching { RootfsInstaller.sha256(archiveFile) }.getOrDefault("")
      if (actual != expectedSha) {
        archiveFile.delete()
        return "sha256 不一致（得到 ${actual.take(12)}…）"
      }
      onOutput("$LABEL 解压安装…")
      val error = installer.installFromArchive(archiveFile, aptMirrorHost, status, true)
      if (error != null) {
        archiveFile.delete()
        return error
      }
      if (cacheFile != null) {
        saveToOfflineCache(archiveFile, cacheFile, onOutput)
      }
      archiveFile.delete()
      null
    } catch (e: Exception) {
      archiveFile.delete()
      e.message ?: e.javaClass.simpleName
    }
  }

  private fun downloadUrl(
      url: String,
      dest: File,
      onProgress: RootfsInstaller.ProgressListener,
  ) {
    val connection =
        (URL(url).openConnection() as HttpURLConnection).apply {
          connectTimeout = 20_000
          readTimeout = 60_000
          setRequestProperty("User-Agent", UbuntuBase.USER_AGENT)
          instanceFollowRedirects = true
        }
    try {
      val code = connection.responseCode
      if (code !in 200..299) throw IOException("HTTP $code")
      val total = connection.contentLengthLong
      var downloaded = 0L
      var lastReport = 0L
      connection.inputStream.use { input ->
        dest.outputStream().buffered().use { output ->
          val buffer = ByteArray(64 * 1024)
          while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
            downloaded += read
            if (downloaded - lastReport >= 512 * 1024) {
              onProgress.onProgress(downloaded, total)
              lastReport = downloaded
            }
          }
        }
      }
      if (total > 0L && downloaded != total) {
        throw IOException("收到的字节数 $downloaded 与服务器声明的 $total 不一致")
      }
      onProgress.onProgress(downloaded, total)
    } finally {
      connection.disconnect()
    }
  }

  private fun saveToOfflineCache(archive: File, cacheFile: File, onOutput: (String) -> Unit) {
    runCatching {
      if (cacheFile.isFile && archive.canonicalPath == cacheFile.canonicalPath) return
      cacheFile.parentFile?.mkdirs()
      val tmp = File(cacheFile.parentFile, ".${cacheFile.name}.tmp-${System.nanoTime()}")
      try {
        archive.copyTo(tmp, overwrite = true)
        Files.move(tmp.toPath(), cacheFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
      } finally {
        tmp.delete()
      }
      onOutput("$LABEL 已保存离线缓存：${cacheFile.absolutePath}")
    }.onFailure { onOutput("$LABEL 保存离线缓存失败：${it.message}") }
  }

  internal data class BaseToolsState(
      val rootfs: File,
      val installed: Boolean,
      val removable: List<String>,
      /** 当前 rootfs 里所有 dpkg 已登记为安装的包，供组件目录判断各栈是否齐备。 */
      val packages: Set<String> = emptySet(),
  )

  internal fun baseToolsState(context: Context): BaseToolsState? =
      synchronized(lock) {
        val ubuntu = container(context)
        if (!ubuntu.isRootfsInstalled) return null
        baseToolsState(ubuntu.rootfs, UbuntuComponentCatalog.list(context))
      }

  // 不用偏好标记：终端、AI 和快照还原都会改变各自 rootfs 的实际包状态。
  internal fun baseToolsState(rootfs: File, components: List<UbuntuComponent>): BaseToolsState? {
    val status = try {
      File(rootfs, "var/lib/dpkg/status").useLines { DpkgStatus.parse(it) }
    } catch (_: IOException) {
      return null
    }
    if (status.installed.isEmpty()) return null
    val installed = status.installed.containsAll(ContainerScripts.BASE_PACKAGES.split(' '))
    if (!installed) return BaseToolsState(rootfs, false, emptyList(), status.installed)

    // procps 来自原始镜像；证书、时区是共享运行环境的一部分。只允许移除明确列出的工具。
    val shared = components.filter { status.installed.containsAll(it.packages) }.flatMap { it.packages }
    val removable = listOf("curl", "wget", "git", "xz-utils", "iputils-ping", "python3-pip")
        .filter { it in status.installed && it !in status.held && it !in shared }
    return BaseToolsState(rootfs, true, removable, status.installed)
  }

  internal fun uninstallBaseTools(
      context: Context,
      confirmed: BaseToolsState,
      onOutput: (String) -> Unit,
  ): Boolean = synchronized(lock) {
    val current = baseToolsState(context)
    if (current == null || current != confirmed || current.removable.isEmpty()) {
      onOutput("$LABEL 当前 Ubuntu 环境或软件包状态已变化，请重新打开菜单。")
      return false
    }
    val packages = current.removable.joinToString(" ") { UbuntuShell.shellQuote(it) }
    // dpkg 不会级联移除依赖它们的包。先模拟整批，遇到依赖冲突不执行真正的移除。
    val result = UbuntuShell.runApt(
        context,
        "dpkg --no-act --remove $packages 2>&1 && dpkg --remove $packages 2>&1",
        BASE_TOOLS_TIMEOUT_MS,
    ) { onOutput(it) }
    when {
      result.failure != null -> onOutput("$LABEL ${result.failure}")
      result.timedOut -> onOutput("$LABEL 卸载超时。")
      !result.isSuccess -> onOutput("$LABEL 卸载失败，退出码 ${result.exitCode}。")
    }
    UbuntuAuditLog.record(context, "ubuntu_remove_base_tools", packages, result.isSuccess)
    result.isSuccess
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
        try {
          UbuntuNetworkPolicy.requireNetwork(context, "安装 Ubuntu 基础工具")
        } catch (e: IOException) {
          onOutput("$LABEL ${e.message}")
          return false
        }
        onOutput("$LABEL 安装基础工具：${ContainerScripts.BASE_PACKAGES}")
        val result =
            c.runScript(
                script = ContainerScripts.INSTALL_BASE_TOOLS,
                aptMirrors = UbuntuMirrorConfig.aptMirrorHosts(context),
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
   * 卸载 Ubuntu 环境（默认卸载当前激活的 rootfs，也可通过 [rootfsId] 指定）。
   *
   * <p>默认后端是 Ubuntu 且卸载了激活 rootfs 时改回 Termux：否则下一次 AI 执行命令会报
   * 「后端不可用」。
   *
   * @return 成功时为 null；不能卸载时是原因
   */
  @JvmStatic
  @JvmOverloads
  fun uninstall(context: Context, rootfsId: String? = null): String? =
      synchronized(lock) {
        val running = LinuxContainer.activeRunCount
        if (running > 0) {
          return "有 $running 条命令正在 Ubuntu 环境里执行，请等它们结束后再卸载。"
        }
        // 先停掉受管服务，避免删 rootfs 时它们还在写文件。
        com.tom.rv2ide.ubuntu.UbuntuServiceManager.stopAll(context)
        com.tom.rv2ide.ubuntu.UbuntuServiceKeepAliveService.stop(context)
        val linuxDir = UbuntuRootfsRegistry.linuxDir(context)
        val activeId = UbuntuRootfsRegistry.activeId(context)
        val activeName = UbuntuRootfsRegistry.activeRootfsName(context)
        val requested = rootfsId?.takeIf { it.isNotBlank() }
        val entries = UbuntuRootfsRegistry.listIn(linuxDir)
        val entry =
            if (requested == null) {
              entries.firstOrNull {
                it.id == activeId ||
                    File(it.path.ifBlank { File(linuxDir, it.id).absolutePath }).name == activeName
              }
            } else {
              entries.firstOrNull {
                it.id == requested ||
                    it.name == requested ||
                    File(it.path.ifBlank { File(linuxDir, it.id).absolutePath }).name == requested
              }
            }
        val rootfsName: String =
            when {
              entry != null -> UbuntuRootfsRegistry.entryDirName(entry, linuxDir)
              requested == null -> activeName
              UbuntuRootfsRegistry.isValidRootfsName(requested) &&
                  File(linuxDir, requested).exists() -> requested
              else -> return "未找到要卸载的 rootfs：$requested"
            }
        val targetEntryId = entry?.id ?: requested ?: activeId
        val removingActive =
            requested == null || targetEntryId == activeId || rootfsName == activeName
        val c =
            LinuxContainer(context, null, rootfsName, UbuntuRuntimeOptions.noSeccomp(context))
        c.sweepLeftoverProcesses()
        RootfsInstaller(c).uninstall()
        if (entry != null) {
          UbuntuRootfsRegistry.remove(context, entry.id, force = true)
        } else {
          val stale =
              UbuntuRootfsRegistry.listIn(linuxDir).firstOrNull {
                it.id == targetEntryId ||
                    File(it.path.ifBlank { File(linuxDir, it.id).absolutePath }).name == rootfsName
              }
          if (stale != null) {
            UbuntuRootfsRegistry.remove(context, stale.id, force = true)
          }
        }
        if (removingActive) {
          val settings = AgentToolSettings(context)
          if (settings.getShellBackendId() == BACKEND_ID) {
            settings.setShellBackendId("termux")
          }
          // 清理指向已卸载 Ubuntu 的项目级后端覆盖，避免项目会话继续报「后端不可用」。
          val prefs =
              context.applicationContext.getSharedPreferences("ai_agent_tools", Context.MODE_PRIVATE)
          val editor = prefs.edit()
          for (key in prefs.all.keys) {
            if ((key.startsWith("project_shell_backend:") ||
                    key.startsWith("task_shell_backend:")) &&
                prefs.getString(key, null) == BACKEND_ID) {
              editor.remove(key)
            }
          }
          editor.apply()
        }
        UbuntuAuditLog.record(
            context, "ubuntu_uninstall", "rootfs=$rootfsName active=$removingActive", true)
        if (c.rootfs.exists()) "部分文件没能删除：${c.rootfs.absolutePath}" else null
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
    return UbuntuStorageManager.directoryBytes(root)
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
