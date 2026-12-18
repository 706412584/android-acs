package org.appdevforall.codeonthego.idetooltips

import android.content.Context
import android.view.View

/**
 * 文档库 tooltip 展示入口占位：04 文档库 Phase 3 接入真实实现前保持 no-op，
 * 避免插件 tooltip 调用崩溃。
 */
object TooltipManager {
  @JvmStatic
  fun showTooltip(
      context: Context,
      anchorView: View,
      category: String,
      tag: String,
  ) {
    // no-op until documentation db runtime is wired (04 Phase 3)
  }
}
