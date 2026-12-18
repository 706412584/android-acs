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
import java.util.concurrent.ConcurrentHashMap
import org.appdevforall.codeonthego.plugins.services.ToolSourceRegistry

/**
 * 把 [HostToolSourceRegistry] 里的插件工具来源同步进 ACS 的 [ToolRegistry]（09 阶段 2）。
 *
 * <p>每次来源变化（注册/注销/notifyToolsChanged）重建适配器集合：移除不再提供的工具，
 * 其余注册/覆盖。命名空间化名称保证不会遮蔽内置工具。
 */
class PluginToolBridge(
    private val toolRegistry: ToolRegistry,
    private val sourceRegistry: HostToolSourceRegistry,
) : ToolSourceRegistry.ToolSourceListener {

  private val adapters = ConcurrentHashMap<String, PluginToolSourceAdapter>()

  init {
    sourceRegistry.addToolSourceListener(this)
  }

  override fun onToolSourcesChanged(providerId: String) {
    sync()
  }

  @Synchronized
  fun sync() {
    val desired = LinkedHashMap<String, PluginToolSourceAdapter>()
    sourceRegistry.getToolSources().forEach { source ->
      val specs = runCatching { source.listTools() }.getOrDefault(emptyList())
      specs.forEach { spec ->
        val adapter = PluginToolSourceAdapter(source, spec)
        desired[adapter.getName()] = adapter
      }
    }

    val stale = adapters.keys.toSet() - desired.keys
    stale.forEach { name ->
      toolRegistry.unregister(name)
      adapters.remove(name)
    }
    desired.forEach { (name, adapter) ->
      toolRegistry.register(adapter)
      adapters[name] = adapter
    }
  }

  /** 卸载/测试用：停止监听并移除全部插件工具。 */
  @Synchronized
  fun detach() {
    sourceRegistry.removeToolSourceListener(this)
    adapters.keys.forEach { toolRegistry.unregister(it) }
    adapters.clear()
  }

  fun adapterFor(name: String): PluginToolSourceAdapter? = adapters[name]

  fun registeredNames(): Set<String> = adapters.keys.toSet()
}
