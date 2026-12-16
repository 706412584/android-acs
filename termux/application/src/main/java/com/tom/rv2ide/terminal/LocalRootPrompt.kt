/*
 * This file is part of AndroidCodeStudio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.terminal

import com.tom.rv2ide.utils.Environment
import java.io.File
import org.slf4j.LoggerFactory

/**
 * 本地“假 root”提示符文案（Termux / Ubuntu 共用）。
 *
 * <p><b>为什么只改 PS1</b>：用户要的是终端里显示 `root@localhost` 的观感，**不是**
 * 真实设备 root。进程身份不变——Termux 会话仍以应用 UID 运行，Ubuntu 会话仍是
 * proot `-0` 的容器内假 root。真实 root（Magisk 授权后 `su`）保留自己的提示符。
 *
 * <p><b>为什么写入 bash.bashrc / root/.bashrc 而不是仅设环境变量</b>：PS1 环境变量会
 * 被 `su` 等子进程继承，可能把假提示符带进真实 root 会话；写进启动文件并按
 * `id -u` 判断，真实 root 走自己的分支。块带标记，重复执行只更新不叠加。
 */
object LocalRootPrompt {

    private val log = LoggerFactory.getLogger(LocalRootPrompt::class.java)

    private const val BEGIN = "# >>> ACS local root prompt >>>"
    private const val END = "# <<< ACS local root prompt <<<"

    /** Termux 交互 shell：仅非 root 显示本地 root 文案；真实 uid 0 原样交给系统。 */
    private val TERMUX_BLOCK = """
        |$BEGIN
        |# 仅提示符文案：进程仍以应用 UID 运行，不是真实 root。
        |# 真实 uid 0 不触碰 PS1——保留 shell 自己的 root 提示符。
        |if [ -n "${'$'}PS1" ] && [ "${'$'}(id -u 2>/dev/null || echo 1)" != "0" ]; then
        |  PS1='\[\e[0;32m\]root@localhost\[\e[0m\]:\[\e[0;34m\]\w\[\e[0m\]# '
        |fi
        |$END
    """.trimMargin()

    /** Ubuntu（proot）会话：容器内固定是假 root，统一 root@localhost 文案。 */
    private val UBUNTU_BLOCK = """
        |$BEGIN
        |# 仅提示符文案：proot -0 的容器内假 root，不是设备 root。
        |if [ -n "${'$'}PS1" ] && [ "${'$'}(id -u)" = "0" ]; then
        |  PS1='\[\e[0;32m\]root@localhost\[\e[0m\]:\[\e[0;34m\]\w\[\e[0m\]# '
        |fi
        |$END
    """.trimMargin()

    /** 确保 Termux 全局 bashrc 带有本地 root 提示符块（幂等）。 */
    @JvmStatic
    fun ensureTermux() {
        // 环境未初始化时不写：File(null, ...) 会抛异常，而提示符只是视觉优化。
        val prefix = Environment.PREFIX ?: return
        ensure(File(prefix, "etc/bash.bashrc"), TERMUX_BLOCK)
    }

    /** 确保指定 rootfs 的 /root/.bashrc 带有本地 root 提示符块（幂等）。 */
    @JvmStatic
    fun ensureUbuntu(rootfsDir: File) {
        ensure(File(rootfsDir, "root/.bashrc"), UBUNTU_BLOCK)
    }

    private fun ensure(file: File, block: String) {
        try {
            val parent = file.parentFile ?: return
            if (!parent.isDirectory) return
            val old = if (file.isFile) file.readText() else ""
            val marker = Regex(
                Regex.escape(BEGIN) + ".*?" + Regex.escape(END) + "\\n?",
                RegexOption.DOT_MATCHES_ALL,
            )
            val stripped = if (BEGIN in old) old.replace(marker, "") else old
            val updated = stripped.trimEnd() + "\n\n" + block + "\n"
            // 内容没变就不写：TerminalActivity 每次打开都会调用，避免无谓重写。
            if (updated == old) return
            // 原子替换：进程在写入中途被杀时，不会留下被截断的 bashrc。
            val tmp = File(parent, file.name + ".acs-tmp")
            tmp.writeText(updated)
            try {
                java.nio.file.Files.move(
                    tmp.toPath(),
                    file.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: Exception) {
                java.nio.file.Files.move(
                    tmp.toPath(),
                    file.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
            }
        } catch (e: Exception) {
            // 提示符只是视觉优化，失败不能影响终端启动。
            log.warn("Failed to apply local root prompt to {}", file, e)
        }
    }
}
