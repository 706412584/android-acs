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

import android.content.Context
import com.tom.rv2ide.ai.protocol.AppProxy
import com.tom.rv2ide.ai.tool.ToolContext
import com.tom.rv2ide.ai.tool.api.ToolResult
import com.tom.rv2ide.github.GhCliInstaller
import com.tom.rv2ide.proot.Binding
import com.tom.rv2ide.proot.LinuxContainer
import com.tom.rv2ide.utils.GhCliPaths
import com.tom.rv2ide.utils.UbuntuEnvironment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy

/**
 * `github_cli` / `github_cli_write` 的共用执行逻辑。
 *
 * <p>令牌来自统一 [com.tom.rv2ide.github.GitHubTokenStore]（经 `TokenProvider` 注入），只写进
 * 子进程环境 `GH_TOKEN`——不拼进命令行、不落配置目录（`GH_CONFIG_DIR=/tmp/acs-gh` 每次重置），
 * 输出返回前把 token 明文替换为 `***`。执行走 proot Ubuntu 的 [LinuxContainer.run]，`gh`
 * 以单文件绑定挂到 `/usr/local/bin/gh`；首次使用自动按需下载（约 13 MB，见 [GhCliInstaller]）。
 */
internal object GitHubCliSupport {
  private const val DEFAULT_TIMEOUT_SECONDS = 120L
  private const val MAX_TIMEOUT_SECONDS = 600L

  fun parameters(write: Boolean): JSONObject =
    JSONObject()
      .put("type", "object")
      .put(
        "properties",
        JSONObject()
          .put(
            "args",
            JSONObject()
              .put("type", "array")
              .put(
                "items",
                JSONObject().put("type", "string").put("minLength", 1),
              ).put(
                "description",
                if (write) {
                  "gh 的参数数组（不含 gh 本身），第一条是命令、第二条是子命令。" +
                    "例如 [\"pr\",\"create\",\"--title\",\"标题\",\"--body\",\"正文\",\"--base\",\"main\",\"--head\",\"feat\"]、" +
                    "[\"pr\",\"comment\",\"12\",\"--body\",\"评论\"]、[\"release\",\"create\",\"v1.0\",\"--notes\",\"说明\",\"app.apk\"]。"
                } else {
                  "gh 的参数数组（不含 gh 本身），第一条是命令、第二条是子命令。" +
                    "例如 [\"pr\",\"list\",\"--limit\",\"10\"]、[\"pr\",\"view\",\"12\",\"--json\",\"title,state,url\"]、" +
                    "[\"run\",\"view\",\"123\",\"--log\"]、[\"release\",\"list\"]、[\"search\",\"issues\",\"bug\",\"--repo\",\"owner/repo\"]。"
                },
              ),
          ).put(
            "timeout_seconds",
            JSONObject()
              .put("type", "integer")
              .put("minimum", 10)
              .put("maximum", MAX_TIMEOUT_SECONDS)
              .put(
                "description",
                "最长等待秒数，默认 $DEFAULT_TIMEOUT_SECONDS，上限 $MAX_TIMEOUT_SECONDS。",
              ),
          ),
      ).put("required", JSONArray().put("args"))

  fun execute(
    toolName: String,
    write: Boolean,
    appContext: Context,
    tokenProvider: GitHubActionsBuildTool.TokenProvider,
    input: JSONObject,
    context: ToolContext?,
  ): ToolResult {
    val args =
      parseArgs(input)
        ?: return error(toolName, "args 必须是字符串数组，例如 [\"pr\",\"list\"]。")
    GitHubCliPolicy.validate(args, write)?.let { return error(toolName, it) }

    val token = tokenProvider.get()?.trim().orEmpty()
    if (token.isEmpty()) {
      return error(
        toolName,
        "尚未登录 GitHub。请先在「插件投稿」或云编译中登录一次（统一 GitHub 登录），再重试。",
      )
    }

    val app = appContext.applicationContext ?: appContext
    if (!UbuntuEnvironment.isInstalled(app)) {
      return error(
        toolName,
        "GitHub CLI 运行在 Ubuntu（proot）环境中，但 Ubuntu 环境尚未安装。" +
          "请先在「构建环境 → 工具链」安装 Ubuntu（或调用 install_build_tool tool=ubuntu）后重试。",
      )
    }

    val home = context?.getHomePath()?.trim().orEmpty()
    if (home.isEmpty()) {
      return error(toolName, "当前会话没有绑定工作区目录，无法确定 gh 的运行目录。请先在编辑器中打开项目。")
    }

    val timeoutSec =
      input
        .optLong("timeout_seconds", DEFAULT_TIMEOUT_SECONDS)
        .coerceIn(10L, MAX_TIMEOUT_SECONDS)
    val isCancelled = {
      context?.getCancellation()?.let { signal -> runCatching { signal.isCancelled() }.getOrDefault(false) }
        ?: false
    }

    val gh =
      try {
        if (GhCliInstaller.isInstalled(app)) {
          GhCliInstaller.binary(app)
        } else {
          context?.reportProgress("首次使用 GitHub CLI：正在下载并解压（约 13 MB）…")
          GhCliInstaller.ensure(
            app,
            onOutput = { line -> context?.reportProgress(line) },
            cancelled = isCancelled,
          )
        }
      } catch (e: Exception) {
        return error(
          toolName,
          "GitHub CLI 下载/安装失败：${e.message ?: e.javaClass.simpleName}。" +
            "可在「构建环境 → 工具链 → Ubuntu → 更多 → GitHub CLI（gh）」重试。",
        )
      }

    val cwd =
      File(home).let { file ->
        if (file.isDirectory) runCatching { file.canonicalPath }.getOrDefault(home) else home
      }
    val commandLine =
      "cd ${LinuxContainer.shellQuote(cwd)} && exec ${LinuxContainer.shellQuote(GhCliPaths.GUEST_BIN)} " +
        args.joinToString(" ") { LinuxContainer.shellQuote(it) }

    val env = HashMap<String, String>()
    env["GH_TOKEN"] = token
    env["GH_CONFIG_DIR"] = "/tmp/acs-gh"
    env["GH_HOST"] = "github.com"
    // 非交互：任何提示都直接失败而不是等一个永远不会来的输入；不分页不弹更新提示。
    env["GH_PROMPT_DISABLED"] = "1"
    env["GH_PAGER"] = "cat"
    env["PAGER"] = "cat"
    env["GH_NO_UPDATE_NOTIFIER"] = "1"
    env["GH_TELEMETRY"] = "disabled"
    env["DO_NOT_TRACK"] = "1"
    env["NO_COLOR"] = "1"
    applyProxyEnv(env)

    context?.reportProgress("运行 gh ${args.take(2).joinToString(" ")}…")
    val result =
      try {
        UbuntuEnvironment.container(app).run(
          command = listOf("/bin/bash", "-lc", commandLine),
          cwd = cwd,
          extraBindings = listOf(Binding(gh.absolutePath, GhCliPaths.GUEST_BIN)),
          timeoutMs = timeoutSec * 1000L,
          isCancelled = isCancelled,
          env = env,
        )
      } catch (e: Exception) {
        return error(toolName, "执行 gh 失败：${e.message ?: e.javaClass.simpleName}")
      }

    val redacted = GitHubCliPolicy.redact(buildOutput(result.stdout, result.stderr), token)
    result.failure?.let { return error(toolName, GitHubCliPolicy.redact(it, token)) }
    if (result.cancelled) return error(toolName, "已取消。")
    if (result.timedOut) {
      return error(
        toolName,
        "gh 命令超时（${timeoutSec}s）。" + if (redacted.isBlank()) "" else "\n$redacted",
      )
    }
    if (result.exitCode != 0) {
      return error(
        toolName,
        ToolResult.truncateContent(
          if (redacted.isBlank()) {
            "gh 退出码 ${result.exitCode}（无输出）"
          } else {
            "gh 退出码 ${result.exitCode}：\n$redacted"
          },
        ),
      )
    }
    return ToolResult.of(
      "",
      toolName,
      ToolResult.truncateContent(redacted.ifBlank { "gh 命令执行成功（无输出）" }),
      false,
    )
  }

  private fun buildOutput(
    stdout: String,
    stderr: String,
  ): String {
    val out = stdout.trimEnd()
    val err = stderr.trimEnd()
    return buildString {
      if (out.isNotEmpty()) append(out)
      if (err.isNotEmpty()) {
        if (isNotEmpty()) append('\n')
        append(if (out.isNotEmpty()) "[stderr]\n" else "")
        append(err)
      }
    }
  }

  private fun parseArgs(input: JSONObject): List<String>? {
    val array = input.optJSONArray("args") ?: return null
    val args = ArrayList<String>(array.length())
    for (i in 0 until array.length()) {
      val item = array.opt(i)
      if (item !is String) return null
      args += item
    }
    return args
  }

  /** gh 只认 Go 的 HTTPS_PROXY/HTTP_PROXY，不读 Android 系统代理：从 AppProxy 取出现有代理写进环境。 */
  private fun applyProxyEnv(env: MutableMap<String, String>) {
    val proxy =
      try {
        AppProxy.proxyFor("api.github.com")
      } catch (_: Throwable) {
        Proxy.NO_PROXY
      }
    if (proxy.type() != Proxy.Type.HTTP) return
    val address = proxy.address()
    if (address !is InetSocketAddress) return
    val url = "http://${address.hostString}:${address.port}"
    env["HTTP_PROXY"] = url
    env["HTTPS_PROXY"] = url
    env["NO_PROXY"] = "localhost,127.0.0.1,::1"
  }

  private fun error(
    toolName: String,
    message: String,
  ): ToolResult = ToolResult.of("", toolName, message, true)
}
