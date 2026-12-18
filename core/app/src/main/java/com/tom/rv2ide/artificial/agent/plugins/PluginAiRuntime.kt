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
package com.tom.rv2ide.artificial.agent.plugins

import com.tom.rv2ide.ai.tool.ToolRegistry
import org.appdevforall.codeonthego.plugins.services.LlmInferenceService
import org.appdevforall.codeonthego.plugins.services.SharedServices
import org.appdevforall.codeonthego.plugins.services.ToolSourceRegistry

/**
 * AI 插件化接口的宿主装配点（09 阶段 1/2）：创建并发布 [LlmInferenceService] 与
 * [ToolSourceRegistry] 到 `SharedServices`，并把插件工具适配进每个会话的 [ToolRegistry]。
 */
object PluginAiRuntime {

  @Volatile private var llmService: HostLlmInferenceService? = null

  @Volatile private var toolSourceRegistry: HostToolSourceRegistry? = null

  fun initialize() {
    if (llmService != null) return
    synchronized(this) {
      if (llmService != null) return
      val llm = HostLlmInferenceService()
      val tools = HostToolSourceRegistry()
      SharedServices.register(LlmInferenceService::class.java, llm)
      SharedServices.register(ToolSourceRegistry::class.java, tools)
      llmService = llm
      toolSourceRegistry = tools
      PluginBackendResolver.install()
    }
  }

  fun llm(): HostLlmInferenceService? = llmService

  fun toolSources(): HostToolSourceRegistry? = toolSourceRegistry

  /** 把当前注册的插件工具（按命名空间）加入本次会话的工具表。 */
  @JvmStatic
  fun registerToolsInto(registry: ToolRegistry) {
    val sources = toolSourceRegistry?.getToolSources() ?: return
    sources.forEach { source ->
      val specs = runCatching { source.listTools() }.getOrDefault(emptyList())
      specs.forEach { spec ->
        runCatching { registry.register(PluginToolSourceAdapter(source, spec)) }
      }
    }
  }
}
