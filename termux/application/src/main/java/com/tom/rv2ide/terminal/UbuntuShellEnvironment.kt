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

import android.content.Context
import com.termux.shared.shell.ShellUtils
import com.termux.shared.shell.command.ExecutionCommand
import com.termux.shared.shell.command.environment.IShellEnvironment
import java.util.HashMap

/**
 * Ubuntu 容器会话的环境。
 *
 * <p><b>为什么不能沿用 [com.termux.shared.termux.shell.command.environment.TermuxShellEnvironment]</b>：
 * 它会给进程注入 termux-exec 的 `LD_PRELOAD`。那个库靠拦截 execve 把 `/bin/sh` 之类的路径
 * 重写到 Termux 前缀，对 proot 这种需要按原样 execve 的程序是干扰——proot 拉不起客户机程序。
 * 容器会话必须用一个干净的环境。
 *
 * <p>返回的环境由 [com.tom.rv2ide.proot.LinuxContainer.terminalEnvironment] 构造：从宿主
 * 环境起步（proot 是 Android 动态链接程序，需要 `ANDROID_ROOT` 等变量），去掉会干扰容器的
 * 几项，再叠加容器里的 `PATH`、`HOME`、`PROOT_*` 等。
 *
 * @param workingDirectory 会话的宿主工作目录
 * @param containerEnvironment 容器会话的完整环境
 */
class UbuntuShellEnvironment(
    private val workingDirectory: String,
    private val containerEnvironment: Map<String, String>,
) : IShellEnvironment {

  override fun getDefaultWorkingDirectoryPath(): String = workingDirectory

  override fun getDefaultBinPath(): String = "/system/bin"

  /** 可执行文件已经是 proot 的绝对路径，参数原样拼上即可，不做登录 shell 的改写。 */
  override fun setupShellCommandArguments(executable: String, arguments: Array<String>?): Array<String> =
      ShellUtils.setupShellCommandArguments(executable, arguments)

  override fun setupShellCommandEnvironment(
      currentPackageContext: Context,
      executionCommand: ExecutionCommand,
  ): HashMap<String, String> = HashMap(containerEnvironment)
}
