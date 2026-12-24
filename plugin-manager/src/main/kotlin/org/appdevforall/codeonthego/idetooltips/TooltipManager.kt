package org.appdevforall.codeonthego.idetooltips

import android.content.Context
import android.view.View

/**
 * Compatibility bridge for the CoGo package name used by plugin-manager's `IdeTooltipService`.
 *
 * Delegates to ACS's real tooltip UI in `:core:idetooltips` (04 Phase 3), so plugin tooltips
 * render the same documentation-db popup as built-in controls.
 */
object TooltipManager {
  @JvmStatic
  fun showTooltip(
    context: Context,
    anchorView: View,
    category: String,
    tag: String,
  ) {
    com.tom.rv2ide.idetooltips.ToolTipManager
      .showTooltip(context, anchorView, category, tag)
  }
}
