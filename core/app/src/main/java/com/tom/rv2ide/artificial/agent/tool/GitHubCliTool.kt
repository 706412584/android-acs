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
 * GitHub CLI（gh）只读查询工具。
 *
 * <p>运行在 proot Ubuntu 环境里（首次使用自动按需下载约 13 MB，不随 APK 打包）；token 用统一
 * [com.tom.rv2ide.github.GitHubTokenStore] 经环境变量 `GH_TOKEN` 注入，只开放只读子命令。
 * 写命令在 [GitHubCliWriteTool]，拆分理由同其他 GitHub 工具：权限层按工具分级。
 */
class GitHubCliTool(
  private val appContext: Context,
  private val tokenProvider: GitHubActionsBuildTool.TokenProvider,
) : BaseTool() {
  override fun getName(): String = ToolNames.GITHUB_CLI

  override fun getDescription(): String =
    "用 GitHub CLI（gh，运行在 Ubuntu/proot 环境）执行只读查询。args 是 gh 的参数数组（不含 gh 本身），" +
      "例如 [\"pr\",\"list\",\"--limit\",\"10\"]、[\"pr\",\"view\",\"12\",\"--json\",\"title,state,url\"]、" +
      "[\"run\",\"view\",\"123\",\"--log\"]、[\"release\",\"list\"]、[\"search\",\"issues\",\"bug\",\"--repo\",\"owner/repo\"]。" +
      "只读支持：pr(list/view/diff/checks/status)、issue(list/view/status)、run(list/view)、workflow(list/view)、" +
      "release(list/view)、repo view、search(repos/issues/prs/code/commits)、status；不开放 api/auth。" +
      "写操作用 github_cli_write。需已安装 Ubuntu 环境；首次使用会自动下载 gh（约 13 MB）。"

  override fun getCategory(): ToolCategory = ToolCategory.READ

  override fun getDisplayCategory(): ToolDisplayCategory = ToolDisplayCategory.READ

  override fun isAllowedInReadonlyMode(): Boolean = true

  override fun isConcurrencySafe(): Boolean = true

  override fun getParameters(): JSONObject = GitHubCliSupport.parameters(write = false)

  override fun execute(
    input: JSONObject,
    context: ToolContext?,
  ): ToolResult =
    GitHubCliSupport.execute(
      toolName = getName(),
      write = false,
      appContext = appContext,
      tokenProvider = tokenProvider,
      input = input,
      context = context,
    )
}
