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

package com.tom.rv2ide.artificial.agent

import android.content.Context
import com.tom.rv2ide.ai.tool.ShellBackend
import com.tom.rv2ide.ai.tool.ShellRequest
import com.tom.rv2ide.ai.tool.ToolExecutionScope
import com.tom.rv2ide.proot.LinuxContainer
import com.tom.rv2ide.proot.ProotLayout
import com.tom.rv2ide.proot.UbuntuBase
import com.tom.rv2ide.utils.UbuntuEnvironment
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import org.slf4j.LoggerFactory

/**
 * 在 Ubuntu（proot）容器里执行 shell 命令。
 *
 * <p><b>为什么需要</b>：Termux 的软件包是按 bionic 编译的，glibc 生态里的很多工具和服务端
 * 软件装不上。这个后端把命令跑进完整的 Ubuntu 用户空间，有 apt 可用。
 *
 * <p><b>权限级别与 Termux 相同</b>：容器内用 proot 的 `-0` 伪装成 root，但进程实际以本 App 的
 * uid 运行，没有 adb 和 root 能力。[identity] 返回真实 uid，安全策略、审批和审计都按
 * 普通后端处理。
 *
 * <p><b>路径一致</b>：工作目录按宿主上的真实路径绑定进容器，模型在命令里看到和写下的
 * 路径与文件工具里的一致，不需要换算。
 */
class UbuntuShellBackend(context: Context) : ShellBackend {

  companion object {
    const val ID = UbuntuEnvironment.BACKEND_ID

    private val log = LoggerFactory.getLogger(UbuntuShellBackend::class.java)

    /** 每个 App 进程只清理一次上次留下的容器进程。 */
    private val swept = AtomicBoolean(false)

    /** 当前安装包含本机架构的 proot 时才注册这个后端，见 `AgentOrchestrator`。 */
    @JvmStatic
    fun isSupported(context: Context): Boolean = UbuntuEnvironment.isSupported(context)
  }

  private val appContext = context.applicationContext
  private val container: LinuxContainer
    get() = UbuntuEnvironment.container(appContext)

  override fun id(): String = ID

  override fun displayName(): String = "Ubuntu ${UbuntuBase.SERIES}（proot）"

  override fun forExecution(): ShellBackend = UbuntuShellBackend(appContext)

  override fun identity(): ShellBackend.Identity {
    // 绑定项带上安装标记的修改时间：卸载重装后旧的审批不应继续生效。
    val marker = File(container.rootfs, ProotLayout.MARKER)
    return ShellBackend.Identity(
        android.os.Process.myUid(),
        "${ToolExecutionScope.processInstanceId()}:ubuntu:${marker.lastModified()}",
    )
  }

  // 只做文件检查：生成提示词时也会调用，不能有任何耗时操作。
  override fun isAvailable(): Boolean = container.isProotAvailable && container.isRootfsInstalled

  override fun isPresent(): Boolean = isAvailable()

  override fun unavailableReason(): String =
      when {
        !container.isProotAvailable -> "当前安装包不含 ${container.ubuntuAbi} 架构的 proot，无法使用 Ubuntu 环境。"
        !container.isRootfsInstalled ->
            "Ubuntu 环境未安装。可以在「构建环境 → 工具链」里安装，或调用 install_build_tool 安装 ubuntu。"
        else -> ""
      }

  override fun hasAdbPrivileges(): Boolean = false

  override fun hasRootPrivileges(): Boolean = false

  override fun hasCliToolchain(): Boolean = true

  override fun capabilitySummary(): String =
      "Ubuntu ${UbuntuBase.SERIES} 用户空间，可以用 apt 安装 glibc 生态的软件（服务端程序、" +
          "Python 包的原生扩展等）。容器内已经是 root，不要加 sudo；" +
          "没有本机的 adb 和 root 权限；Android SDK、NDK 和 gradle 构建仍用 termux 后端；" +
          "经 ptrace 转发系统调用，执行比 termux 慢。"

  override fun execute(
      request: ShellRequest?,
      sink: ShellRequest.ShellOutputSink?,
  ): ShellRequest.ShellResult {
    if (request == null || request.command.trim().isEmpty()) {
      return ShellRequest.ShellResult.error("命令为空")
    }
    if (!isAvailable()) {
      return ShellRequest.ShellResult.error(unavailableReason())
    }
    if (!request.matchesIdentity(identity()) || request.isCancellationRequested) {
      return ShellRequest.ShellResult.error("执行身份已改变或调用已取消，未创建进程。")
    }
    if (swept.compareAndSet(false, true)) {
      container.sweepLeftoverProcesses()
    }

    // cd 与绑定必须用同一个路径：/sdcard 之类的软链在容器里不存在。
    val cwd =
        request.cwd.takeIf { it.isNotBlank() }?.let { runCatching { File(it).canonicalPath }.getOrNull() }
    val stdinFile = writeStdin(request.stdin)
    try {
      val command =
          if (stdinFile != null) "( ${request.command}\n) < ${LinuxContainer.shellQuote("/tmp/${stdinFile.name}")}"
          else request.command
      val result =
          container.run(
              command = container.shellCommand(command, cwd),
              cwd = cwd,
              timeoutMs = request.timeoutMs,
              isCancelled = { request.isCancellationRequested },
              onOutput = sink?.let { s -> { line: String -> s.onOutput(line + "\n") } },
          )
      result.failure?.let {
        return ShellRequest.ShellResult.error(it)
      }
      return ShellRequest.ShellResult(
          result.exitCode,
          result.stdout,
          result.stderr,
          result.timedOut || result.cancelled,
          false,
      )
    } catch (e: RuntimeException) {
      log.error("Ubuntu 命令执行失败", e)
      return ShellRequest.ShellResult.error("命令执行异常: ${e.message}")
    } finally {
      stdinFile?.delete()
    }
  }

  /** proot 不转交标准输入，把它写进容器的 /tmp 再重定向。没有 stdin 时返回 null。 */
  private fun writeStdin(stdin: String?): File? {
    if (stdin.isNullOrEmpty()) {
      return null
    }
    return runCatching {
          File(container.rootfs, "tmp/acs-stdin-${System.nanoTime()}").apply {
            parentFile?.mkdirs()
            writeText(stdin)
          }
        }
        .getOrNull()
  }
}
