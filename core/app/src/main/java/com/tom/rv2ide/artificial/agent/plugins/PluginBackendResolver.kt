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

import com.tom.rv2ide.ai.protocol.ModelProtocolFactory
import org.appdevforall.codeonthego.plugins.services.LlmInferenceService
import org.appdevforall.codeonthego.plugins.services.SharedServices

/**
 * 把 `plugin:<backendId>` 形式的 [com.tom.rv2ide.ai.protocol.ModelConfig] 路由到
 * [PluginBackendProtocol]（09 阶段 1）。
 *
 * <p>内置服务商配置不受影响：解析器只对插件前缀返回非 null。
 */
object PluginBackendResolver {

  @Volatile private var installed = false

  fun install() {
    if (installed) return
    installed = true
    ModelProtocolFactory.setPluginResolver { config ->
      if (PluginLlmAdapters.isPluginConfig(config)) {
        PluginBackendProtocol { SharedServices.get(LlmInferenceService::class.java) }
      } else {
        null
      }
    }
  }

  fun uninstallForTest() {
    installed = false
    ModelProtocolFactory.setPluginResolver(null)
  }
}
