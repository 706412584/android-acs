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
import com.tom.rv2ide.ai.tool.BaseTool
import com.tom.rv2ide.ai.tool.ToolContext
import com.tom.rv2ide.ai.tool.api.ToolCategory
import com.tom.rv2ide.ai.tool.api.ToolDisplayCategory
import com.tom.rv2ide.ai.tool.api.ToolNames
import com.tom.rv2ide.ai.tool.api.ToolResult
import org.json.JSONObject

/**
 * GitHub CLI（gh）写命令工具：每次调用需要用户确认。
 *
 * <p>与 [GitHubCliTool] 拆开是因为 `needsConfirmation()` 无参数、权限层按工具分级；混在一起会
 * 让只读查询也弹确认框。只开放列出的写命令（create/comment/close/reopen/merge、release
 * create/upload、workflow run、run rerun/cancel），不开放 `auth`/`api`/`repo delete` 等。
 */
class GitHubCliWriteTool(
  private val appContext: Context,
  private val tokenProvider: GitHubActionsBuildTool.TokenProvider,
) : BaseTool() {
  override fun getName(): String = ToolNames.GITHUB_CLI_WRITE

  override fun getDescription(): String =
    "用 GitHub CLI（gh，运行在 Ubuntu/proot 环境）执行写操作，每次调用需要用户确认（AUTO 模式除外）。" +
      "args 是 gh 的参数数组（不含 gh 本身），例如 [\"pr\",\"create\",\"--title\",\"标题\",\"--body\",\"正文\",\"--base\",\"main\",\"--head\",\"feat\"]、" +
      "[\"pr\",\"comment\",\"12\",\"--body\",\"评论\"]、[\"pr\",\"merge\",\"12\",\"--squash\"]、" +
      "[\"issue\",\"create\",\"--title\",\"标题\",\"--body\",\"正文\"]、" +
      "[\"release\",\"create\",\"v1.0\",\"--notes\",\"说明\",\"app-release.apk\"]、" +
      "[\"release\",\"upload\",\"v1.0\",\"assets/app.apk\"]、[\"workflow\",\"run\",\"build.yml\"]。" +
      "支持：pr(create/comment/close/reopen/merge)、issue(create/comment/close/reopen)、" +
      "release(create/upload)、workflow run、run(rerun/cancel)。非交互执行：内容必须通过参数提供" +
      "（--title/--body/--notes 等），不会弹编辑器或浏览器。只读查询用 github_cli。"

  override fun getCategory(): ToolCategory = ToolCategory.SYSTEM

  override fun getDisplayCategory(): ToolDisplayCategory = ToolDisplayCategory.WRITE

  override fun needsConfirmation(): Boolean = true

  override fun isAllowedInReadonlyMode(): Boolean = false

  override fun getParameters(): JSONObject = GitHubCliSupport.parameters(write = true)

  override fun execute(
    input: JSONObject,
    context: ToolContext?,
  ): ToolResult =
    GitHubCliSupport.execute(
      toolName = getName(),
      write = true,
      appContext = appContext,
      tokenProvider = tokenProvider,
      input = input,
      context = context,
    )
}
