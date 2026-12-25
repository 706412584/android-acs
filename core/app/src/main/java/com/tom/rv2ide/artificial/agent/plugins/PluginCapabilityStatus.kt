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

import org.appdevforall.codeonthego.plugins.services.CapabilityStatus
import org.appdevforall.codeonthego.plugins.services.LlmInferenceService
import org.appdevforall.codeonthego.plugins.services.ToolSourceRegistry

/**
 * 09 阶段 3：把已注册插件后端 / 工具来源的能力状态归一成 UI 可展示的条目。
 *
 * <p>按契约：未实现 `StatusReporting*` 时读作 AVAILABLE；后端 `isAvailable == false`
 * 表示尚未配置好，不调用其 `getStatus()`，界面按 DEGRADED 展示；状态读取必须便宜、
 * 非阻塞且异常隔离（插件实现抛错不能拖垮设置页）。
 */
object PluginCapabilityStatus {

  enum class Kind {
    BACKEND,
    TOOL_SOURCE,
  }

  data class Entry(
      val kind: Kind,
      val id: String,
      val name: String,
      val status: CapabilityStatus,
      val message: String?,
  )

  @JvmStatic
  @JvmOverloads
  fun entries(
      llm: HostLlmInferenceService? = PluginAiRuntime.llm(),
      tools: HostToolSourceRegistry? = PluginAiRuntime.toolSources(),
  ): List<Entry> {
    val result = mutableListOf<Entry>()
    runCatching { llm?.getAvailableBackends() }.getOrNull().orEmpty().forEach { backend ->
      runCatching { backendEntry(backend) }.getOrNull()?.let { result += it }
    }
    runCatching { tools?.getToolSources() }.getOrNull().orEmpty().forEach { source ->
      runCatching { toolSourceEntry(source) }.getOrNull()?.let { result += it }
    }
    return result
  }

  @JvmStatic
  fun backendEntry(backend: LlmInferenceService.LlmBackend): Entry {
    val id = runCatching { backend.id }.getOrDefault("")
    val name = runCatching { backend.name }.getOrDefault(id)
    val available = runCatching { backend.isAvailable }.getOrDefault(false)
    val reporter = backend as? LlmInferenceService.StatusReportingBackend
    val status =
        if (!available) {
          CapabilityStatus.DEGRADED
        } else {
          runCatching { reporter?.status ?: CapabilityStatus.AVAILABLE }
              .getOrDefault(CapabilityStatus.DEGRADED)
        }
    val message =
        if (status == CapabilityStatus.AVAILABLE) {
          null
        } else {
          runCatching { reporter?.statusMessage }.getOrNull()?.takeIf { it.isNotBlank() }
        }
    return Entry(Kind.BACKEND, id, name.ifBlank { id }, status, message)
  }

  @JvmStatic
  fun toolSourceEntry(source: ToolSourceRegistry.ToolSource): Entry {
    val id = runCatching { source.providerId }.getOrDefault("")
    val name = runCatching { source.displayName }.getOrDefault(id)
    val reporter = source as? ToolSourceRegistry.StatusReportingToolSource
    val status =
        runCatching { reporter?.status ?: CapabilityStatus.AVAILABLE }
            .getOrDefault(CapabilityStatus.DEGRADED)
    val message =
        if (status == CapabilityStatus.AVAILABLE) {
          null
        } else {
          runCatching { reporter?.statusMessage }.getOrNull()?.takeIf { it.isNotBlank() }
        }
    return Entry(Kind.TOOL_SOURCE, id, name.ifBlank { id }, status, message)
  }
}
