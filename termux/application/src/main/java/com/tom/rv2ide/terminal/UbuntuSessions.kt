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

package com.tom.rv2ide.terminal

import android.app.Activity
import android.content.Intent
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.termux.R
import com.termux.app.TermuxService
import com.termux.shared.shell.command.ExecutionCommand
import com.termux.shared.shell.command.ExecutionCommand.Runner
import com.termux.shared.termux.shell.TermuxShellManager
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession
import com.termux.terminal.TerminalSession
import com.tom.rv2ide.proot.Binding
import com.tom.rv2ide.proot.FakeProcFiles
import com.tom.rv2ide.proot.LinuxContainer
import com.tom.rv2ide.projects.IProjectManager
import com.tom.rv2ide.utils.Environment
import com.tom.rv2ide.utils.GhCliPaths
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/**
 * 新建 Ubuntu（proot）终端会话，供独立终端 Activity 与编辑器底部的终端页签共用。
 *
 * <p>可执行文件是 proot，rootfs 与目录绑定都在参数里；环境用 [UbuntuShellEnvironment]，
 * 不能沿用 Termux 的——后者注入 termux-exec 的 `LD_PRELOAD`，会让 proot 拉不起客户机程序。
 * 项目目录按原路径绑定，会话默认落在项目目录里；没有打开的项目时落在 HOME。
 *
 * <p>环境未安装时弹出安装引导并返回 null，不会建一个起来就退出的会话。
 */
object UbuntuSessions {

  /**
   * 创建并登记一个 Ubuntu 会话（新建前先清理上次 App 进程留下的容器进程）。
   *
   * @return 新建的会话；环境未安装（已弹出引导）或创建失败（已提示）时为 null
   */
  @JvmStatic
  fun create(activity: Activity, service: TermuxService?): TermuxSession? =
      create(activity, service, null, null)

  /**
   * 创建并登记一个 Ubuntu 会话，可指定初始工作目录与会话名。
   *
   * @param startDir 指定初始目录（文件管理器/项目菜单使用）；空则用当前项目目录，否则 HOME
   * @param sessionName 指定会话标题；空则自动生成「Ubuntu」「Ubuntu (2)」等唯一名称
   */
  @JvmStatic
  fun create(
      activity: Activity,
      service: TermuxService?,
      startDir: String?,
      sessionName: String?,
  ): TermuxSession? {
    if (service == null) {
      Toast.makeText(activity, R.string.msg_cannot_create_terminal_session, Toast.LENGTH_SHORT)
          .show()
      return null
    }

    val container = LinuxContainer(activity)
    // 上次 App 进程被结束时留下的 proot 可能还在跑：新建会话前顺手清掉。
    // 只清比当前进程更早启动的，正在用的会话不会受影响。
    container.sweepLeftoverProcesses()
    if (!container.isProotAvailable || !container.isRootfsInstalled) {
      val message =
          if (!container.isProotAvailable) {
            activity.getString(
                R.string.terminal_ubuntu_no_proot,
                container.missingProotFiles().joinToString("、"))
          } else {
            activity.getString(R.string.terminal_ubuntu_not_installed)
          }
      MaterialAlertDialogBuilder(activity)
          .setTitle(R.string.terminal_ubuntu_session)
          .setMessage(message)
          .setPositiveButton(R.string.terminal_ubuntu_go_install) { _, _ ->
            // 构建环境页在 app 模块，本模块不依赖它，按类名启动。
            // "build_environment_page"/"tools" 与 BuildEnvironmentActivity.Page.TOOLS 一致；
            // 若将来改了页面参数，最坏情况只是停在默认页，不会崩溃。
            activity.startActivity(
                Intent()
                    .setClassName(
                        activity.packageName, "com.tom.rv2ide.activities.BuildEnvironmentActivity")
                    .putExtra("build_environment_page", "tools"))
          }
          .setNegativeButton(android.R.string.cancel, null)
          .show()
      return null
    }

    // 本地“假 root”提示符文案（仅 PS1；容器内本来就是 proot -0 的假 root）。
    LocalRootPrompt.ensureUbuntu(container.rootfs)

    val explicitDir = startDir?.trim()?.takeIf { it.isNotEmpty() }
    val projectDir = runCatching { IProjectManager.getInstance().projectDirPath }.getOrNull()
    val chosenDir =
        (explicitDir ?: projectDir)?.takeIf { it.isNotBlank() && File(it).isDirectory }?.let {
          runCatching { File(it).canonicalPath }.getOrDefault(it)
        }
    val bindings = ArrayList<Binding>()
    if (chosenDir != null) bindings += Binding.same(chosenDir)
    // 按需下载的 gh（若已安装）以单文件绑定挂进容器：终端里可直接 gh --version / gh api。
    // 不注入 GH_TOKEN（这是交互终端，凭据由用户自行管理；AI 工具走专用注入路径）。
    GhCliPaths.bindingHost(activity.filesDir)?.let { bindings += Binding(it, GhCliPaths.GUEST_BIN) }
    val hostCwd = chosenDir ?: Environment.HOME.absolutePath
    val shellId = TermuxShellManager.getNextShellId()

    val baseName =
        sessionName?.trim()?.takeIf { it.isNotEmpty() }
            ?: activity.getString(R.string.terminal_ubuntu_session)
    val title = uniqueSessionName(service, baseName)

    // /proc 替身：用户会在终端里跑 ps/top，App 无权读的那几个文件要让它们读到替身。
    // 生命周期跟随会话：会话结束后刷新线程自行退出（会话对象在创建后才拿得到）。
    val sessionHolder = AtomicReference<TerminalSession?>()
    val fakeProc =
        FakeProcFiles.open(
            activity.cacheDir, "term-$shellId", isAlive = { sessionHolder.get()?.isRunning == true })

    val argv =
        container.terminalArgv(
            listOf("/bin/bash", "-l"),
            bindings,
            chosenDir ?: "/root",
            fakeProcBinds = fakeProc.binds)
    val command =
        ExecutionCommand(
            shellId,
            argv.first(),
            argv.drop(1).toTypedArray(),
            null,
            hostCwd,
            Runner.TERMINAL_SESSION.getRunnerName(),
            false)
    command.shellName = title
    val session =
        service.createTermuxSession(
            command, UbuntuShellEnvironment(hostCwd, container.terminalEnvironment()))
    if (session == null) {
      fakeProc.close()
      Toast.makeText(activity, R.string.msg_cannot_create_terminal_session, Toast.LENGTH_SHORT)
          .show()
    } else {
      sessionHolder.set(session.terminalSession)
      session.terminalSession.mSessionName = title
    }
    return session
  }

  /** 同一进程中允许多个 Ubuntu 会话，标题保持唯一。 */
  @JvmStatic
  fun uniqueSessionName(service: TermuxService, baseName: String): String {
    val existing =
        runCatching {
              service.termuxSessions
                  .mapNotNull { it.terminalSession.mSessionName?.trim() }
                  .filter { it.isNotEmpty() }
                  .toSet()
            }
            .getOrDefault(emptySet())
    if (existing.isEmpty() || baseName !in existing) return baseName
    var index = 2
    while (existing.contains("$baseName ($index)")) index++
    return "$baseName ($index)"
  }
}
