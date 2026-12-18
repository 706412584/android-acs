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

import com.tom.rv2ide.ai.tool.BaseTool
import com.tom.rv2ide.ai.tool.ToolContext
import com.tom.rv2ide.ai.tool.api.ToolCategory
import com.tom.rv2ide.ai.tool.api.ToolDisplayCategory
import com.tom.rv2ide.ai.tool.api.ToolResult
import java.util.concurrent.TimeUnit
import org.appdevforall.codeonthego.plugins.services.ToolSourceRegistry
import org.json.JSONObject

/**
 * 把一个插件 [ToolSourceRegistry.ToolSpec] 适配成 ACS 的 [BaseTool]（09 阶段 2）。
 *
 * <p>命名空间化为 `plugin__<providerId>__<toolName>`，避免覆盖内置工具；原工具名通过
 * [ToolSourceRegistry.ToolInvocation.getToolName] 传回插件。第三方工具默认需要审批
 * （[requiresApproval] 默认 true），只读工具可并发执行。
 */
class PluginToolSourceAdapter(
    val source: ToolSourceRegistry.ToolSource,
    val spec: ToolSourceRegistry.ToolSpec,
    private val invokeTimeoutSeconds: Long = 120L,
) : BaseTool() {

  override fun getName(): String = namespacedName(source, spec)

  override fun getDescription(): String = spec.getDescription()

  override fun getCategory(): ToolCategory =
      if (spec.isReadOnly()) ToolCategory.READ else ToolCategory.PLUGIN

  override fun getDisplayCategory(): ToolDisplayCategory = ToolDisplayCategory.PLUGIN

  override fun needsConfirmation(): Boolean = spec.getSettingRequiresApproval()

  override fun isAllowedInReadonlyMode(): Boolean = spec.isReadOnly()

  override fun isConcurrencySafe(): Boolean = spec.isReadOnly()

  override fun getParameters(): JSONObject {
    val schema = runCatching { spec.getParametersSchema() }.getOrNull() ?: emptyMap()
    return if (schema.isEmpty()) JSONObject() else JSONObject(schema)
  }

  override fun execute(input: JSONObject, context: ToolContext): ToolResult {
    val callId = context.getToolCallId().ifEmpty { "plugin_call_${System.nanoTime()}" }
    val args = PluginLlmAdapters.jsonObjectToMap(input)

    val invocation =
        object : ToolSourceRegistry.ToolInvocation {
          override fun getArguments(): Map<String, Any?> = LinkedHashMap(args)

          override fun getCallId(): String = callId

          override fun getProjectRoot(): String? =
              context.getOpenProjectPath().takeIf { it.isNotBlank() }

          override fun getToolName(): String = spec.getName()
        }

    return try {
      val outcome =
          source.invoke(invocation).get(invokeTimeoutSeconds, TimeUnit.SECONDS)
      if (outcome.isSuccess()) {
        ToolResult.of(callId, getName(), outcome.getOutput(), false)
      } else {
        val detail =
            listOfNotNull(outcome.getErrorMessage(), outcome.getOutput())
                .filter { it.isNotBlank() }
                .joinToString("\n")
                .ifEmpty { "Plugin tool '${spec.getName()}' failed" }
        ToolResult.of(callId, getName(), detail, true)
      }
    } catch (e: Exception) {
      val cause =
          (e as? java.util.concurrent.ExecutionException)?.cause
              ?: (e as? java.util.concurrent.CompletionException)?.cause
              ?: e
      ToolResult.of(callId, getName(), cause.message ?: cause.javaClass.simpleName, true)
    }
  }

  fun cancel(callId: String) {
    runCatching { source.cancel(callId) }
  }

  private fun ToolSourceRegistry.ToolSpec.getSettingRequiresApproval(): Boolean =
      runCatching { requiresApproval() }.getOrDefault(true)

  companion object {
    private const val NAMESPACE_PREFIX = "plugin__"

    fun namespacedName(
        source: ToolSourceRegistry.ToolSource,
        spec: ToolSourceRegistry.ToolSpec,
    ): String = "$NAMESPACE_PREFIX${source.getProviderId()}__${spec.getName()}"
  }
}
