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

import com.tom.rv2ide.ai.protocol.ModelConfig
import com.tom.rv2ide.ai.protocol.ModelMessage
import com.tom.rv2ide.ai.tool.api.ToolInfo
import org.appdevforall.codeonthego.plugins.services.LlmInferenceService
import org.json.JSONArray
import org.json.JSONObject

/**
 * ACS 协议层与插件 LLM 契约之间的值类型转换（09 阶段 1）。
 *
 * <p>跨边界只传 JDK 值类型：schema 里的 [JSONObject]/[JSONArray] 会递归转成
 * `Map<String, Any?>` / `List<Any?>`。
 */
object PluginLlmAdapters {

  const val PLUGIN_PROVIDER_PREFIX = "plugin:"

  /** 由 ACS 的 [ModelConfig] 构造插件契约的 [LlmInferenceService.LlmConfig]。 */
  fun toLlmConfig(config: ModelConfig): LlmInferenceService.LlmConfig {
    val backendId = backendIdOf(config) ?: config.id
    val llm =
        LlmInferenceService.LlmConfig(backendId).apply {
          modelName = config.modelId
          temperature = 0.7f
          maxTokens = 2048
        }
    return llm
  }

  /** 从 ProviderConfig 约定的 `plugin:<backendId>` 前缀解析后端 ID。 */
  fun backendIdOf(config: ModelConfig): String? {
    if (config.id.startsWith(PLUGIN_PROVIDER_PREFIX)) {
      return config.id.removePrefix(PLUGIN_PROVIDER_PREFIX).takeIf { it.isNotEmpty() }
    }
    if (config.baseUrl.startsWith("$PLUGIN_PROVIDER_PREFIX//")) {
      return config.baseUrl.removePrefix("$PLUGIN_PROVIDER_PREFIX//").takeIf { it.isNotEmpty() }
    }
    return null
  }

  /** 是否属于插件后端配置。 */
  fun isPluginConfig(config: ModelConfig): Boolean = backendIdOf(config) != null

  /** 由 ACS 消息构造插件聊天消息。 */
  fun toChatMessage(message: ModelMessage): LlmInferenceService.ChatMessage {
    val role =
        when (message.role.uppercase()) {
          "USER" -> LlmInferenceService.ChatMessage.Role.USER
          "ASSISTANT" -> LlmInferenceService.ChatMessage.Role.ASSISTANT
          "SYSTEM" -> LlmInferenceService.ChatMessage.Role.SYSTEM
          "TOOL" -> LlmInferenceService.ChatMessage.Role.TOOL
          else -> LlmInferenceService.ChatMessage.Role.USER
        }
    return if (role == LlmInferenceService.ChatMessage.Role.TOOL) {
      LlmInferenceService.ChatMessage.toolResult(
          message.toolCallId.ifEmpty { "tool_call" },
          message.toolName.ifEmpty { "tool" },
          message.content,
      )
    } else {
      LlmInferenceService.ChatMessage(role, message.content)
    }
  }

  /** 由 ACS 的 [ToolInfo] 构造插件契约的工具定义。 */
  fun toToolDefinition(tool: ToolInfo): LlmInferenceService.ToolDefinition {
    val schema =
        runCatching { jsonObjectToMap(tool.parameters) }.getOrNull()
    return LlmInferenceService.ToolDefinition(tool.name, tool.description, schema)
  }

  /** 递归把 [JSONObject] 转为仅含 JDK 类型的 Map。 */
  fun jsonObjectToMap(obj: JSONObject): Map<String, Any?> {
    val map = LinkedHashMap<String, Any?>()
    val keys = obj.keys()
    while (keys.hasNext()) {
      val key = keys.next()
      map[key] = jsonValue(obj.opt(key))
    }
    return map
  }

  private fun jsonValue(value: Any?): Any? =
      when (value) {
        null,
        JSONObject.NULL -> null
        is JSONObject -> jsonObjectToMap(value)
        is JSONArray -> (0 until value.length()).map { jsonValue(value.opt(it)) }
        else -> value
      }

  /** 把插件工具调用的参数 Map 序列化为 JSON 字符串。 */
  fun argumentsToJson(args: Map<String, Any?>?): String =
      if (args == null) "{}" else JSONObject(args).toString()
}
