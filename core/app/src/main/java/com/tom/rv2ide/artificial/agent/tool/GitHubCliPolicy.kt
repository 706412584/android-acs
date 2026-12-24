/*
 *  This file is part of AndroidIDE-ACS.
 *
 *  AndroidIDE-ACS is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE-ACS is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidIDE-ACS.  If not, see <https://www.gnu.org/licenses/>.
 */
package com.tom.rv2ide.artificial.agent.tool

import java.util.Locale

/**
 * `github_cli` / `github_cli_write` 的命令白名单与输出脱敏（纯逻辑，可 JVM 单测）。
 *
 * <p>只开放查/写日常需要的子命令：`auth`（会打印/改写凭据）、`api`（可绕过按 action 的
 * 权限粒度与确认门，等价于整把 token 交给任意 REST 调用）、`config`、`extension` 等一律不开放。
 * 参数以 argv 数组直接交给容器执行（不经过 shell 拼接），但仍拒绝会拉起浏览器/编辑器的参数。
 */
object GitHubCliPolicy {
  private val READ_COMMANDS =
    mapOf(
      "pr" to setOf("list", "view", "diff", "checks", "status"),
      "issue" to setOf("list", "view", "status"),
      "run" to setOf("list", "view"),
      "workflow" to setOf("list", "view"),
      "release" to setOf("list", "view"),
      "repo" to setOf("view"),
      "search" to setOf("repos", "issues", "prs", "code", "commits"),
    )

  /** 只有单个动词的只读命令。 */
  private val READ_SINGLE = setOf("status")

  private val WRITE_COMMANDS =
    mapOf(
      "pr" to setOf("create", "comment", "close", "reopen", "merge"),
      "issue" to setOf("create", "comment", "close", "reopen"),
      "release" to setOf("create", "upload"),
      "workflow" to setOf("run"),
      "run" to setOf("rerun", "cancel"),
    )

  /** 拉起浏览器/编辑器或输出调试信息（可能含 Authorization 头）。 */
  private val BLOCKED_FLAGS = setOf("--web", "-w", "--editor", "--debug")

  private const val MAX_ARGS = 64
  private const val MAX_ARG_LENGTH = 8192

  private val TOKEN_PATTERN =
    Regex("(?:gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,})")

  /**
   * 校验 gh 参数数组（不含 `gh` 本身）。
   *
   * @param write true 为 `github_cli_write`（写命令），false 为 `github_cli`（只读）
   * @return null 表示允许；否则返回给模型的拒绝原因
   */
  @JvmStatic
  fun validate(
    args: List<String>,
    write: Boolean,
  ): String? {
    if (args.isEmpty()) {
      return "args 不能为空：请传 gh 的参数数组（不含 gh 本身），例如 [\"pr\",\"list\"]。"
    }
    if (args.size > MAX_ARGS) return "参数过多（最多 $MAX_ARGS 个）。"
    for (arg in args) {
      if (arg.isEmpty()) return "参数不能为空字符串。"
      if (arg.length > MAX_ARG_LENGTH) return "单个参数过长（最多 $MAX_ARG_LENGTH 字符）。"
      if (arg.any { it == '\n' || it == '\r' || it == '\u0000' }) return "参数不能包含换行或控制字符。"
      val flag = arg.substringBefore('=').lowercase(Locale.ROOT)
      if (flag in BLOCKED_FLAGS) {
        return "不支持参数 $arg（会打开浏览器/编辑器或输出调试信息）。"
      }
    }
    val command = args[0]
    if (command.startsWith("-")) {
      return "第一条参数必须是 gh 子命令（如 pr / issue / run），不能是全局参数。"
    }
    if (!write) {
      if (command in READ_SINGLE) return null
      val subs =
        READ_COMMANDS[command]
          ?: return "github_cli 不支持命令「$command」。只读支持：pr/issue/run/workflow/release/repo/search/status；写操作用 github_cli_write。"
      val sub = args.getOrNull(1)
      if (sub == null || sub.startsWith("-")) {
        return "需要在命令后给出子命令，例如 [\"$command\",\"${subs.first()}\"]。"
      }
      if (sub !in subs) {
        return "github_cli 不支持「$command $sub」。可用：${subs.joinToString(" / ")}"
      }
      return null
    }
    val subs =
      WRITE_COMMANDS[command]
        ?: return "github_cli_write 不支持命令「$command」。支持：pr/issue/release/workflow/run；只读查询用 github_cli。"
    val sub = args.getOrNull(1)
    if (sub == null || sub.startsWith("-")) {
      return "需要在命令后给出子命令，例如 [\"$command\",\"${subs.first()}\"]。"
    }
    if (sub !in subs) {
      return "github_cli_write 不支持「$command $sub」。可用：${subs.joinToString(" / ")}"
    }
    return null
  }

  /** 把输出里的 token 明文替换为 `***`（含常见 GitHub token 形态的兜底）。 */
  @JvmStatic
  fun redact(
    text: String,
    token: String,
  ): String {
    if (text.isEmpty()) return text
    var out = text
    if (token.isNotEmpty()) out = out.replace(token, "***")
    return TOKEN_PATTERN.replace(out, "***")
  }
}
