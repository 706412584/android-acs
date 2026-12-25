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
package com.tom.rv2ide.preferences

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.preference.Preference
import com.tom.rv2ide.artificial.agent.plugins.PluginAiRuntime
import com.tom.rv2ide.artificial.agent.plugins.PluginCapabilityStatus
import com.tom.rv2ide.resources.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.parcelize.Parcelize
import org.appdevforall.codeonthego.plugins.services.CapabilityStatus
import org.appdevforall.codeonthego.plugins.services.LlmInferenceService
import org.appdevforall.codeonthego.plugins.services.ToolSourceRegistry

/**
 * 09 阶段 3：插件后端 / 工具来源能力状态入口（Providers 页）。
 *
 * <p>未实现 `StatusReporting*` 的旧插件按契约读作 AVAILABLE；状态变化通过宿主服务
 * 监听器实时刷新弹窗（`BackendChangeListener` / `ToolSourceListener`）。读取不触网，
 * 完全遵循插件契约的「便宜、非阻塞」要求。
 */
@Parcelize
internal class PluginCapabilityPreference(
    override val key: String = "ai_agent_plugin_capabilities",
    override val title: Int = R.string.ai_agent_plugin_capabilities_title,
    override val summary: Int? = R.string.ai_agent_plugin_capabilities_summary,
) : BasePreference() {

  override fun onCreatePreference(context: Context): Preference {
    return Preference(context).apply {
      key = this@PluginCapabilityPreference.key
      title = context.getString(this@PluginCapabilityPreference.title)
      summary = summaryText(context)
    }
  }

  override fun onPreferenceClick(preference: Preference): Boolean {
    val context = preference.context
    val dialog =
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.ai_agent_plugin_capabilities_title)
            .setMessage(capabilityText(context, PluginCapabilityStatus.entries()))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    val handler = Handler(Looper.getMainLooper())
    val refresh = {
      if (dialog.isShowing) {
        dialog.setMessage(capabilityText(context, PluginCapabilityStatus.entries()))
      }
    }
    val backendListener = LlmInferenceService.BackendChangeListener { handler.post { refresh() } }
    val toolListener =
        object : ToolSourceRegistry.ToolSourceListener {
          override fun onToolSourcesChanged(providerId: String) {
            handler.post { refresh() }
          }

          override fun onToolSourceStatusChanged(providerId: String) {
            handler.post { refresh() }
          }
        }
    val llm = PluginAiRuntime.llm()
    val tools = PluginAiRuntime.toolSources()
    llm?.addBackendChangeListener(backendListener)
    tools?.addToolSourceListener(toolListener)
    dialog.setOnDismissListener {
      llm?.removeBackendChangeListener(backendListener)
      tools?.removeToolSourceListener(toolListener)
    }
    return true
  }

  private fun summaryText(context: Context): String {
    val count = PluginCapabilityStatus.entries().size
    return "${context.getString(R.string.ai_agent_plugin_capabilities_summary)} · $count"
  }

  private fun capabilityText(
      context: Context,
      entries: List<PluginCapabilityStatus.Entry>,
  ): String {
    if (entries.isEmpty()) return context.getString(R.string.ai_agent_plugin_capabilities_none)
    return entries.joinToString("\n") { entry ->
      val label =
          when (entry.kind) {
            PluginCapabilityStatus.Kind.BACKEND ->
                context.getString(R.string.ai_agent_plugin_capability_backend, entry.name, entry.id)
            PluginCapabilityStatus.Kind.TOOL_SOURCE ->
                context.getString(
                    R.string.ai_agent_plugin_capability_tool_source, entry.name, entry.id)
          }
      val status =
          when (entry.status) {
            CapabilityStatus.AVAILABLE ->
                context.getString(R.string.ai_agent_plugin_capability_available)
            CapabilityStatus.CONNECTING ->
                context.getString(R.string.ai_agent_plugin_capability_connecting)
            else -> context.getString(R.string.ai_agent_plugin_capability_degraded)
          }
      val message = entry.message?.let { " — $it" }.orEmpty()
      "$label · $status$message"
    }
  }
}
