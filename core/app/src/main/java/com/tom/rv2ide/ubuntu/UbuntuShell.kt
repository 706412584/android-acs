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

package com.tom.rv2ide.ubuntu

import android.content.Context
import com.tom.rv2ide.proot.ContainerScripts
import com.tom.rv2ide.proot.LinuxContainer
import com.tom.rv2ide.proot.ProotResult
import com.tom.rv2ide.utils.UbuntuEnvironment
import java.io.File
import java.util.function.Consumer

/**
 * 在 Ubuntu（proot）容器里运行一次性命令的小封装。
 *
 * <p>Kotlin 函数类型的回调对 Java 工具类不友好，这里统一收敛成
 * [java.util.function.Consumer]，工具侧直接传 lambda。
 */
object UbuntuShell {

  @JvmStatic
  @JvmOverloads
  fun runBash(
      context: Context,
      script: String,
      timeoutMs: Long,
      onLine: Consumer<String>? = null,
  ): ProotResult =
      UbuntuEnvironment.container(context).run(
          command = listOf("/bin/bash", "-lc", script),
          timeoutMs = timeoutMs,
          onOutput = onLine?.let { consumer -> { line: String -> consumer.accept(line) } },
      )

  @JvmStatic
  @JvmOverloads
  fun runScript(
      context: Context,
      script: String,
      timeoutMs: Long,
      onLine: Consumer<String>? = null,
  ): ProotResult =
      UbuntuEnvironment.container(context).runScript(
          script = script,
          timeoutMs = timeoutMs,
          onOutput = onLine?.let { consumer -> { line: String -> consumer.accept(line) } },
      )

  /**
   * 串行执行一条 apt 命令：复用 `/tmp/acs-apt.lock` 互斥锁，避免与基础工具安装/其他
   * apt 工具并发修改索引；`DEBIAN_FRONTEND=noninteractive` 防止 debconf 弹交互提示。
   */
  @JvmStatic
  @JvmOverloads
  fun runApt(
      context: Context,
      command: String,
      timeoutMs: Long,
      onLine: Consumer<String>? = null,
  ): ProotResult {
    val script =
        buildString {
          appendLine("export DEBIAN_FRONTEND=noninteractive")
          appendLine(ContainerScripts.APT_LOCK_ACQUIRE)
          appendLine("(")
          appendLine(command)
          appendLine(")")
          appendLine("rc=\$?")
          appendLine(ContainerScripts.APT_LOCK_RELEASE)
          appendLine("exit \$rc")
        }
    return runScript(context, script, timeoutMs, onLine)
  }

  @JvmStatic fun shellQuote(value: String): String = LinuxContainer.shellQuote(value)

  /** 容器 rootfs 的宿主路径（用于在容器 `/tmp` 落临时文件，如回滚快照）。 */
  @JvmStatic
  fun containerRootfs(context: Context): File = UbuntuEnvironment.container(context).rootfs
}
