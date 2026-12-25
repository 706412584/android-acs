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
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.preference.Preference
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tom.rv2ide.artificial.agent.plugins.PluginAiRuntime
import com.tom.rv2ide.artificial.agent.plugins.PluginCapabilityStatus
import com.tom.rv2ide.resources.R
import kotlinx.parcelize.Parcelize
import org.appdevforall.codeonthego.plugins.services.CapabilityStatus
import org.appdevforall.codeonthego.plugins.services.LlmInferenceService
import org.appdevforall.codeonthego.plugins.services.ToolSourceRegistry

/**
 * 09 阶段 3：插件后端 / 工具来源能力状态入口（AI 设置 → 能力页）。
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
    }
  }

  override fun onCreateView(context: Context): Preference {
    val pref = super.onCreateView(context)
    // super 之后：此时静态 summary 已写完，动态计数才不会被基类覆盖。
    pref.summary = summaryText(context)
    return pref
  }

  override fun onPreferenceClick(preference: Preference): Boolean {
    val context = preference.context
    val column =
        LinearLayout(context).apply {
          orientation = LinearLayout.VERTICAL
        }
    val scroll = dialogFieldColumn(context, column)
    val render = { renderEntries(context, column, PluginCapabilityStatus.entries()) }
    render()
    val dialog =
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.ai_agent_plugin_capabilities_title)
            .setView(scroll)
            .setPositiveButton(android.R.string.ok, null)
            .create()
    clampDialogScrollHeight(dialog, scroll, context)
    val handler = Handler(Looper.getMainLooper())
    val refresh = { if (dialog.isShowing) render() }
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
    dialog.show()
    return true
  }

  private fun summaryText(context: Context): String {
    val count = PluginCapabilityStatus.entries().size
    return "${context.getString(R.string.ai_agent_plugin_capabilities_summary)} · $count"
  }

  /** 逐条渲染：名称 + 状态胶囊为主行，类型与插件 id 为副行，异常说明另起一行。 */
  private fun renderEntries(
      context: Context,
      container: LinearLayout,
      entries: List<PluginCapabilityStatus.Entry>,
  ) {
    container.removeAllViews()
    if (entries.isEmpty()) {
      container.addView(
          TextView(context).apply {
            setText(R.string.ai_agent_plugin_capabilities_none)
            setTextAppearance(
                com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
            setTextColor(
                MaterialColors.getColor(
                    this, com.google.android.material.R.attr.colorOnSurfaceVariant))
          },
          LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
      return
    }
    entries.forEachIndexed { index, entry ->
      container.addView(
          entryView(context, entry),
          LinearLayout.LayoutParams(
                  ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
              .apply { if (index > 0) topMargin = dpToPx(context, 16) })
    }
  }

  private fun entryView(context: Context, entry: PluginCapabilityStatus.Entry): View {
    val name =
        TextView(context).apply {
          text = entry.name
          setTextAppearance(
              com.google.android.material.R.style.TextAppearance_Material3_TitleMedium)
          setTextColor(
              MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface))
        }
    val status =
        TextView(context).apply {
          text = statusText(context, entry.status)
          setTextAppearance(
              com.google.android.material.R.style.TextAppearance_Material3_LabelMedium)
          val color = MaterialColors.getColor(this, statusColorAttr(entry.status))
          setTextColor(color)
          setPadding(
              dpToPx(context, 8),
              dpToPx(context, 2),
              dpToPx(context, 8),
              dpToPx(context, 2))
          background =
              GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpToPx(context, 999).toFloat()
                setColor(ColorUtils.setAlphaComponent(color, 0x24))
              }
        }
    val top =
        LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
          addView(
              name,
              LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dpToPx(context, 8)
              })
          addView(
              status,
              LinearLayout.LayoutParams(
                  ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    val subtitle =
        TextView(context).apply {
          text = "${kindLabel(context, entry.kind)} · ${entry.id}"
          setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
          setTextColor(
              MaterialColors.getColor(
                  this, com.google.android.material.R.attr.colorOnSurfaceVariant))
        }
    val row =
        LinearLayout(context).apply {
          orientation = LinearLayout.VERTICAL
          addView(
              top,
              LinearLayout.LayoutParams(
                  ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
          addView(
              subtitle,
              LinearLayout.LayoutParams(
                      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                  .apply { topMargin = dpToPx(context, 2) })
          contentDescription = entryDescription(context, entry)
        }
    entry.message?.takeIf { it.isNotBlank() }?.let { message ->
      row.addView(
          TextView(context).apply {
            text = message
            setTextAppearance(
                com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            setTextColor(
                MaterialColors.getColor(
                    this, com.google.android.material.R.attr.colorOnSurfaceVariant))
          },
          LinearLayout.LayoutParams(
                  ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
              .apply { topMargin = dpToPx(context, 4) })
    }
    return row
  }

  private fun kindLabel(context: Context, kind: PluginCapabilityStatus.Kind): String =
      when (kind) {
        PluginCapabilityStatus.Kind.BACKEND ->
            context.getString(R.string.ai_agent_plugin_capability_kind_backend)
        PluginCapabilityStatus.Kind.TOOL_SOURCE ->
            context.getString(R.string.ai_agent_plugin_capability_kind_tool_source)
      }

  private fun statusText(context: Context, status: CapabilityStatus): String =
      when (status) {
        CapabilityStatus.AVAILABLE ->
            context.getString(R.string.ai_agent_plugin_capability_available)
        CapabilityStatus.CONNECTING ->
            context.getString(R.string.ai_agent_plugin_capability_connecting)
        else -> context.getString(R.string.ai_agent_plugin_capability_degraded)
      }

  private fun statusColorAttr(status: CapabilityStatus): Int =
      when (status) {
        CapabilityStatus.AVAILABLE -> com.tom.rv2ide.R.attr.colorPrimary
        CapabilityStatus.CONNECTING -> com.tom.rv2ide.R.attr.colorTertiary
        else -> com.tom.rv2ide.R.attr.colorError
      }

  /** 无障碍朗读用的单句摘要（同时保留旧版每项一行的文案资源）。 */
  private fun entryDescription(
      context: Context,
      entry: PluginCapabilityStatus.Entry,
  ): String {
    val label =
        when (entry.kind) {
          PluginCapabilityStatus.Kind.BACKEND ->
              context.getString(R.string.ai_agent_plugin_capability_backend, entry.name, entry.id)
          PluginCapabilityStatus.Kind.TOOL_SOURCE ->
              context.getString(
                  R.string.ai_agent_plugin_capability_tool_source, entry.name, entry.id)
        }
    val message = entry.message?.let { " — $it" }.orEmpty()
    return "$label · ${statusText(context, entry.status)}$message"
  }
}
