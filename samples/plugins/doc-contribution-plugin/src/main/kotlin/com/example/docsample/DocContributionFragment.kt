package com.example.docsample

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import org.appdevforall.codeonthego.plugins.services.IdeTooltipService

/**
 * 文档贡献示例页：一个按钮作为锚点调用 `IdeTooltipService.showTooltip(view, "overview")`，
 * 展示本插件写入 `documentation.db` 的 tooltip（宿主弹窗：Level 0 summary → 查看更多 →
 * Level 1 detail + 站内链接按钮）。
 *
 * <p>宿主当前未在设置页渲染 `SettingsExtension` 行，页面可经 `PluginScreenActivity` 直接打开
 * （见 README）；宿主也不提供工具栏/返回键，页面自带返回按钮。
 */
class DocContributionFragment : Fragment() {
  private var statusView: TextView? = null

  override fun onCreateView(
    inflater: LayoutInflater,
    container: ViewGroup?,
    savedInstanceState: Bundle?,
  ): View {
    val context = requireContext()
    val root =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(32, 32, 32, 32)
      }
    root.addView(
      Button(context).apply {
        text = "← 返回"
        setOnClickListener { requireActivity().finish() }
      },
    )
    root.addView(
      TextView(context).apply {
        text = "文档贡献（示例）"
        textSize = 20f
        setPadding(0, 16, 0, 8)
      },
    )
    root.addView(
      TextView(context).apply {
        text = "点击下面的按钮，宿主用 IdeTooltipService 显示插件写入的 overview tooltip。"
        setPadding(0, 0, 0, 16)
      },
    )
    root.addView(
      Button(context).apply {
        text = "显示插件 tooltip"
        setOnClickListener { view -> showPluginTooltip(view) }
      },
    )
    statusView =
      TextView(context).apply {
        text = "状态：未调用"
        setPadding(0, 16, 0, 0)
      }
    root.addView(statusView)
    return root
  }

  private fun showPluginTooltip(anchor: View) {
    val service = DocContributionPlugin.contextRef?.services?.get(IdeTooltipService::class.java)
    if (service == null) {
      statusView?.text = "状态：IdeTooltipService 不可用（宿主过旧或插件未启用）"
      return
    }
    service.showTooltip(anchor, "overview")
    statusView?.text = "状态：已调用 showTooltip(\"overview\")"
  }
}
