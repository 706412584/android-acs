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
package com.tom.rv2ide.artificial.agent

/**
 * 09 阶段 3：把 [ProviderUrlValidator] 的判定统一接到服务商配置与 MCP 服务器配置上。
 *
 * <p>不修改/不持久化配置，只做纯判定与问题汇总，供保存前校验或启动前体检调用：
 * - 服务商 `baseUrl`：空白允许（由调用方决定默认地址），非法/公网明文拒绝（除非显式允许）；
 * - MCP `http`/`sse` 服务器：同样按 [org.appdevforall.codeonthego.plugins.net.ServerUrl] 校验；
 *   `stdio` 服务器的 `url` 字段存的是命令名而不是 URL，不参与 URL 校验。
 *
 * <p>`ProviderConfigStore` 的密钥加密迁移与设置页提示属 UI/存储工作（当前被另一会话修改
 * `ProviderConfigStore.kt` 阻塞，未接入本类）。
 */
object ProviderUrlPolicy {

  /** 一条 URL 校验问题。 */
  data class Problem(
      /** 来源标识（如 `provider:deepseek` / `mcp:My Server`）。 */
      val source: String,
      val outcome: ProviderUrlValidator.Outcome,
      val message: String?,
  )

  /** 校验服务商配置的 `baseUrl`。 */
  @JvmStatic
  @JvmOverloads
  fun validateProvider(
      config: ProviderConfig,
      allowCleartextPublic: Boolean = false,
  ): ProviderUrlValidator.Validation =
      ProviderUrlValidator.validate(config.baseUrl, allowCleartextPublic)

  /**
   * 校验 MCP 服务器配置：`stdio` 不校验 URL；`http`/`sse` 使用与插件一致的 [ProviderUrlValidator]。
   */
  @JvmStatic
  @JvmOverloads
  fun validateMcpServer(
      server: McpServers.Server,
      allowCleartextPublic: Boolean = false,
  ): ProviderUrlValidator.Validation {
    if (server.type == McpServers.TYPE_STDIO) {
      return ProviderUrlValidator.Validation(
          ok = true,
          outcome = ProviderUrlValidator.Outcome.OK,
          message = null,
          url = null,
      )
    }
    return ProviderUrlValidator.validate(server.url, allowCleartextPublic)
  }

  /**
   * 汇总一组服务商与 MCP 服务器中所有不合格的 URL（跳过空白 baseUrl 的服务商）。
   *
   * @return 问题列表；空列表表示全部通过
   */
  @JvmStatic
  @JvmOverloads
  fun problems(
      providers: List<ProviderConfig>,
      servers: List<McpServers.Server> = emptyList(),
      allowCleartextPublic: Boolean = false,
  ): List<Problem> {
    val result = mutableListOf<Problem>()
    for (provider in providers) {
      if (provider.baseUrl.isBlank()) continue
      val validation = validateProvider(provider, allowCleartextPublic)
      if (!validation.ok) {
        result +=
            Problem(
                source = "provider:${provider.id.ifBlank { provider.label }}",
                outcome = validation.outcome,
                message = validation.message,
            )
      }
    }
    for (server in servers) {
      val validation = validateMcpServer(server, allowCleartextPublic)
      if (!validation.ok) {
        result +=
            Problem(
                source = "mcp:${server.displayName()}",
                outcome = validation.outcome,
                message = validation.message,
            )
      }
    }
    return result
  }
}
