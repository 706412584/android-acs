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

import java.util.concurrent.CopyOnWriteArrayList
import org.appdevforall.codeonthego.plugins.services.ToolSourceRegistry

/**
 * 宿主侧 [ToolSourceRegistry] 实现（09 阶段 2）。
 *
 * <p>插件工具来源在 `activate()` 中注册、`deactivate()` 时注销；按 `providerId` 去重
 * （后注册替换先注册），注销按实例身份匹配。监听器异常隔离。
 */
class HostToolSourceRegistry : ToolSourceRegistry {

  private val sources = CopyOnWriteArrayList<ToolSourceRegistry.ToolSource>()
  private val listeners = CopyOnWriteArrayList<ToolSourceRegistry.ToolSourceListener>()

  override fun getToolSources(): List<ToolSourceRegistry.ToolSource> = sources.toList()

  override fun registerToolSource(source: ToolSourceRegistry.ToolSource) {
    val existingIndex = sources.indexOfFirst { it.getProviderId() == source.getProviderId() }
    if (existingIndex >= 0) {
      sources[existingIndex] = source
    } else {
      sources.add(source)
    }
    notifyToolsChanged(source.getProviderId())
  }

  override fun unregisterToolSource(source: ToolSourceRegistry.ToolSource) {
    if (sources.removeIf { it === source }) {
      notifyToolsChanged(source.getProviderId())
    }
  }

  override fun notifyToolsChanged(providerId: String) {
    listeners.forEach { listener -> runCatching { listener.onToolSourcesChanged(providerId) } }
  }

  override fun notifyToolSourceStatusChanged(providerId: String) {
    listeners.forEach { listener ->
      runCatching { listener.onToolSourceStatusChanged(providerId) }
    }
  }

  override fun addToolSourceListener(listener: ToolSourceRegistry.ToolSourceListener) {
    listeners.addIfAbsent(listener)
  }

  override fun removeToolSourceListener(listener: ToolSourceRegistry.ToolSourceListener) {
    listeners.remove(listener)
  }
}
