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

package com.tom.rv2ide.proot

import android.content.Context
import android.os.Process
import java.io.File
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger

/**
 * Linux 容器（proot 加 Ubuntu rootfs）在 App 里的入口。
 *
 * <p>用 proot 而不是 Termux 的 bootstrap：proot 不需要 root，它靠 ptrace 改写路径系统调用，
 * 把一份 rootfs 伪装成根目录，所以能直接运行官方的 Ubuntu 镜像，有完整的 apt。
 *
 * <p>位置与启动参数的拼装在 [ProotLayout]（不依赖 Android，可以单测）；这里负责把它们
 * 接到 App 的目录上，并提供「在容器里执行一条命令」的能力。
 */
class LinuxContainer
@JvmOverloads
constructor(
    context: Context,
    /**
     * 工作区目录。未指定时用 `filesDir/workspace`。
     *
     * <p>由调用方注入而不是写死：工作区可能是用户在设置里选的外部目录，终端与助手
     * 必须看到同一份文件。
     */
    private val workspaceOverride: File? = null,
    /**
     * rootfs 目录名。未指定时使用默认的 Ubuntu base（[ProotLayout.DEFAULT_ROOTFS_NAME]），
     * 多个 rootfs 并存时用它区分。
     */
    rootfsName: String? = null,
    /** 是否给 proot 设置 `PROOT_NO_SECCOMP=1`。 */
    noSeccomp: Boolean = false,
) {

  companion object {
    const val UBUNTU_SERIES = ProotLayout.UBUNTU_SERIES
    const val UBUNTU_VERSION = ProotLayout.UBUNTU_VERSION

    /** 终端会话的工作区在容器内的路径。 */
    const val CONTAINER_WORKSPACE = "/root/workspace"

    private val runIds = AtomicInteger()

    /** 正在执行的 [run] 调用数（整个进程共用）。 */
    private val activeRuns = AtomicInteger()

    /**
     * 当前有多少条命令正在容器里执行。
     *
     * <p>卸载前要看它：rootfs 被删掉时，正在执行的命令会读到一半消失的文件，结果不可预期。
     * 只统计经 [run] 进入容器的命令；终端会话不经过这里，由调用方另外判断。
     */
    @JvmStatic
    val activeRunCount: Int
      get() = activeRuns.get()

    /** 把字符串包成 shell 的单引号字面量。 */
    fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    /**
     * 进程路径是否等于 [root] 或在它目录之下。
     *
     * <p>必须按路径分隔符边界判断：`/linux/ubuntu-26.04` 不能匹配同级的
     * `/linux/ubuntu-26.04-staging/...` 或 `/linux/ubuntu-26.04-backup/...`。
     */
    fun isSameOrUnderRoot(processPath: String, root: String): Boolean {
      val base = root.trimEnd('/')
      if (base.isEmpty()) {
        return false
      }
      return processPath == base || processPath.startsWith("$base/")
    }
  }

  private val appContext = context.applicationContext
  private val resolvedRootfsName: String =
      rootfsName ?: ProotRuntimeSettings.activeRootfsName ?: ProotLayout.DEFAULT_ROOTFS_NAME
  private val noSeccompEnabled: Boolean = noSeccomp || ProotRuntimeSettings.noSeccomp

  /** rootfs 目录名（默认 [ProotLayout.DEFAULT_ROOTFS_NAME]）。 */
  val rootfsName: String
    get() = resolvedRootfsName

  /** proot 是否禁用 seccomp 加速（`PROOT_NO_SECCOMP=1`）。 */
  val noSeccomp: Boolean
    get() = noSeccompEnabled

  private val layout =
      ProotLayout(
          prootDir = File(appContext.applicationInfo.nativeLibraryDir),
          linuxDir = File(appContext.filesDir, "linux"),
          is64Bit = Process.is64Bit(),
          rootfsName = resolvedRootfsName,
          noSeccomp = noSeccompEnabled,
      )

  /** rootfs 的存放位置。放在 App 私有目录：rootfs 含大量符号链接与硬链接，外部存储不支持。 */
  val rootfsDir: File
    get() = layout.linuxDir.apply { mkdirs() }

  val rootfs: File
    get() = layout.rootfs

  val workspace: File
    get() = workspaceOverride ?: File(appContext.filesDir, "workspace").apply { mkdirs() }

  /** 当前进程架构对应的 Ubuntu 叫法：arm64 或 armhf。 */
  val ubuntuAbi: String
    get() = layout.ubuntuAbi

  /** proot 本体与 loader 是否就位。安装包不含当前架构的 proot 时为 false。 */
  val isProotAvailable: Boolean
    get() = layout.isProotAvailable

  val isRootfsInstalled: Boolean
    get() = layout.isRootfsInstalled

  fun missingProotFiles(): List<String> = layout.missingProotFiles()

  /** 容器内的环境变量（不含宿主环境）。终端会话请用 [terminalEnvironment]。 */
  fun buildEnv(): Map<String, String> = layout.buildEnv()

  /**
   * 终端会话用的完整环境：宿主环境去掉会干扰容器的变量，再叠加容器变量。
   *
   * <p>环境里用到的兼容库目录要先建好（32 位 proot 需要 `libtalloc.so.2` 软链），
   * 这里的文件操作只有一次 stat，放在入口上不影响性能。
   */
  fun terminalEnvironment(): Map<String, String> {
    ensureCompatLibs()
    return layout.containerEnvironment()
  }

  private fun ensureCompatLibs() {
    ContainerHeal.ensureCompatLibs(
        layout.linuxDir, File(appContext.applicationInfo.nativeLibraryDir))
  }

  /**
   * 终端会话的启动参数：进入交互 shell。
   *
   * <p>默认把工作区绑定到 [CONTAINER_WORKSPACE]（独立助手用）。IDE 的终端希望
   * 项目目录保持原路径，传入 `bindings = [Binding.same(项目目录)]` 与
   * `workDir = 项目目录` 即可，对象是同一个方法。
   *
   * @param guestCommand 要执行的客户机命令，例如 `listOf("/bin/bash", "-l")`
   * @param bindings 目录绑定
   * @param workDir 容器内的初始工作目录，必须已由 [bindings] 或镜像本身提供
   * @param fakeProcBinds 可选的 `/proc` 替身绑定（见 [FakeProcFiles]）。终端会话里用户会跑
   *   `ps`、`top`，没有替身时 App 无权读的那几个文件会让这些命令报错
   */
  fun terminalArgv(
      guestCommand: List<String>,
      bindings: List<Binding> = listOf(Binding(workspace.absolutePath, CONTAINER_WORKSPACE)),
      workDir: String = CONTAINER_WORKSPACE,
      fakeProcBinds: List<String> = emptyList(),
  ): List<String> =
      layout.buildArgv(
          bindings = bindings,
          fakeProcBinds = fakeProcBinds,
          workDir = workDir,
          guestCommand = guestCommand,
      )

  /** 把一条 shell 命令包成「先切到指定目录再执行」的客户机命令。 */
  fun shellCommand(command: String, guestCwd: String? = null): List<String> {
    val cd = guestCwd?.takeIf { it.isNotBlank() }?.let { "cd ${shellQuote(it)} && " } ?: ""
    return listOf("/bin/bash", "-lc", "$cd$command")
  }

  /**
   * 在容器里执行一条命令并等待结束。
   *
   * <p>每次进入容器前都会先做一轮修复（见 [ContainerHeal]）。进入容器有三条路：终端、
   * AI 执行的命令、安装脚本，放在这里才能保证三条路都会经过。
   *
   * @param command 客户机命令。proot 不做 shell 解析，要用 [shellCommand] 包一层
   * @param cwd 宿主上的工作目录。非空时按原路径绑定进容器，容器内外路径一致
   * @param extraBindings 额外的目录绑定
   * @param env 额外的环境变量，会覆盖默认值
   */
  fun run(
      command: List<String>,
      cwd: String? = null,
      extraBindings: List<Binding> = emptyList(),
      timeoutMs: Long,
      isCancelled: (() -> Boolean)? = null,
      onOutput: ((String) -> Unit)? = null,
      env: Map<String, String> = emptyMap(),
      onErrorOutput: ((String) -> Unit)? = null,
  ): ProotResult {
    if (!isProotAvailable) {
      return ProotResult(
          exitCode = -1,
          stdout = "",
          stderr = "",
          timedOut = false,
          cancelled = false,
          failure = "proot 组件缺失：${missingProotFiles().joinToString("、")}",
      )
    }
    if (!isRootfsInstalled) {
      return ProotResult(-1, "", "", timedOut = false, cancelled = false, failure = "Ubuntu 环境未安装")
    }
    heal()

    val bindings = ArrayList<Binding>()
    // 用规范化后的路径绑定：路径里可能含有指向别处的符号链接（如 /sdcard），
    // proot 需要宿主上的真实路径。
    val canonicalCwd =
        cwd?.takeIf { it.isNotBlank() }?.let { runCatching { File(it).canonicalPath }.getOrNull() }
    if (canonicalCwd != null) {
      bindings += Binding.same(canonicalCwd)
    }
    bindings += extraBindings

    activeRuns.incrementAndGet()
    val fakeProc =
        try {
          FakeProcFiles.open(appContext.cacheDir, "run-${runIds.incrementAndGet()}")
        } catch (e: Exception) {
          activeRuns.decrementAndGet()
          throw e
        }
    try {
      val argv =
          layout.buildArgv(
              bindings = bindings,
              fakeProcBinds = fakeProc.binds,
              workDir = "/",
              guestCommand = command,
          )
      val fullEnv = LinkedHashMap(layout.containerEnvironment())
      fullEnv.putAll(env)
      return ProotProcess.run(argv, fullEnv, timeoutMs, isCancelled, onOutput, onErrorOutput)
    } finally {
      fakeProc.close()
      activeRuns.decrementAndGet()
    }
  }

  /**
   * 在容器里执行一段 shell 脚本并等待结束。
   *
   * @param script 脚本正文，由 `/bin/sh` 解释
   * @param aptMirrors 传给脚本的可选镜像站，见 [ContainerScripts.ENV_APT_MIRRORS]
   */
  fun runScript(
      script: String,
      aptMirrors: List<String> = emptyList(),
      timeoutMs: Long,
      isCancelled: (() -> Boolean)? = null,
      onOutput: ((String) -> Unit)? = null,
  ): ProotResult {
    val env =
        buildMap {
          if (aptMirrors.isNotEmpty()) {
            put(ContainerScripts.ENV_APT_MIRRORS, aptMirrors.joinToString(" "))
          }
          put(ContainerScripts.ENV_TIME_ZONE, TimeZone.getDefault().id)
        }
    return run(
        command = listOf("/bin/sh", "-c", script),
        timeoutMs = timeoutMs,
        isCancelled = isCancelled,
        onOutput = onOutput,
        env = env,
    )
  }

  /**
   * 清理上一次 App 进程留下的容器进程。
   *
   * <p>App 进程被结束时，它启动的 proot 与客户机进程不一定跟着结束。它们会继续占着
   * 端口和 CPU，下次启动的服务还会因为端口被占而起不来。
   *
   * <p>只结束**比当前 App 进程更早启动**的相关进程：当前进程正在执行的命令同样是
   * proot 的客户机进程，没有这道时间门槛会把正在跑的命令一起结束掉。
   */
  fun sweepLeftoverProcesses() {
    sweepProcesses(olderThanCurrent = true)
  }

  /**
   * 结束属于本 App 任意 rootfs（`linuxDir` 下的所有目录）或 proot 可执行文件的进程。
   *
   * @param olderThanCurrent true 时只结束比当前 App 进程更早启动的进程
   */
  fun sweepProcesses(olderThanCurrent: Boolean = true) {
    runCatching {
      val procDir = File("/proc")
      val prootPath = File(appContext.applicationInfo.nativeLibraryDir, "libproot.so").absolutePath
      val rootfsPaths = rootfsPathsForSweep()
      val myPid = Process.myPid()
      val myStart =
          if (olderThanCurrent) {
            runCatching { ProcessTree.startTimeTicks(File(procDir, "$myPid/stat").readText()) }
                .getOrDefault(-1L)
          } else {
            -1L
          }
      val dirs = procDir.listFiles { file -> file.name.all { it.isDigit() } } ?: return@runCatching
      for (dir in dirs) {
        val pid = dir.name.toIntOrNull() ?: continue
        if (pid == myPid) {
          continue
        }
        if (olderThanCurrent) {
          val start =
              runCatching { ProcessTree.startTimeTicks(File(dir, "stat").readText()) }
                  .getOrDefault(-1L)
          if (start <= 0 || (myStart > 0 && start >= myStart)) {
            continue
          }
        }
        // 读不到命令行说明属于别的应用，自然跳过。
        val argv =
            runCatching {
                  File(dir, "cmdline")
                      .readBytes()
                      .toString(Charsets.UTF_8)
                      .split('\u0000')
                      .filter { it.isNotBlank() }
                }
                .getOrDefault(emptyList())
        val first = argv.firstOrNull() ?: continue
        // proot 的客户机程序，其命令行的第一项是 rootfs 里的绝对路径。
        // 按分隔符边界匹配，避免 rootfs 同级的兄弟目录（如 ubuntu-26.04-old）被误伤。
        val isContainerProcess =
            isSameOrUnderRoot(first, prootPath) ||
                rootfsPaths.any { rootfsPath -> isSameOrUnderRoot(first, rootfsPath) }
        if (isContainerProcess) {
          runCatching { Process.sendSignal(pid, ProcessTree.SIGKILL) }
        }
      }
    }
  }

  /** 所有可能的 rootfs 根目录：当前 rootfs 加上 `linuxDir` 下已有的各个目录。 */
  private fun rootfsPathsForSweep(): List<String> {
    val paths = LinkedHashSet<String>()
    paths += layout.rootfs.absolutePath
    layout.linuxDir
        .listFiles { file -> file.isDirectory && file.name != ContainerHeal.COMPAT_LIB_DIR }
        ?.forEach { paths += it.absolutePath }
    return paths.map { it.trimEnd('/') }.filter { it.isNotEmpty() }
  }

  /**
   * 执行进入容器前的幂等修复：兼容库软链、CA 证书、resolv.conf、宿主附加组、dpkg 悬空链接。
   *
   * <p>原先只由 [run] 内部调用；独立服务需要在长驻启动前自行触发，因此公开。
   */
  fun heal() {
    ensureCompatLibs()
    ContainerHeal.ensureCaBundle(rootfs) { appContext.assets.open(ContainerHeal.CA_BUNDLE_ASSET) }
    ContainerHeal.ensureResolvConf(rootfs)
    val status =
        runCatching { File("/proc/self/status").useLines { lines -> lines.firstOrNull { it.startsWith("Groups:") } ?: "" } }
            .getOrDefault("")
    ContainerHeal.ensureHostGroups(rootfs, ContainerHeal.hostGroupIds(status))
    ContainerHeal.ensureDpkgIntegrity(rootfs)
  }
}
