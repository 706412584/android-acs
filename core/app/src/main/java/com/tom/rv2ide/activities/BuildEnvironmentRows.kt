/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */

package com.tom.rv2ide.activities

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.annotation.AttrRes
import androidx.annotation.StringRes
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.material.color.MaterialColors
import com.google.android.material.divider.MaterialDivider
import com.google.android.material.textview.MaterialTextView
import com.tom.rv2ide.R
import com.tom.rv2ide.databinding.LayoutBuildEnvironmentLogBinding
import com.tom.rv2ide.databinding.LayoutBuildEnvironmentVersionBinding
import com.tom.rv2ide.ui.WorkspaceStyle
import kotlinx.coroutines.launch

internal fun LinearLayout.addEnvironmentSection(
    style: WorkspaceStyle, @StringRes title: Int, count: Int? = null,
): LinearLayout {
  val heading = LinearLayout(context).apply {
    gravity = Gravity.CENTER_VERTICAL
    setPadding(style.dp(2), style.dp(16), style.dp(2), style.dp(8))
  }
  heading.addView(MaterialTextView(context).apply {
    TextViewCompat.setTextAppearance(this, R.style.acs_ui_text_caption)
    setTextColor(style.hot)
    setTypeface(typeface, Typeface.BOLD)
    setText(title)
    ViewCompat.setAccessibilityHeading(this, true)
  }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
  if (count != null) {
    heading.addView(MaterialTextView(context).apply {
      TextViewCompat.setTextAppearance(this, R.style.acs_ui_text_caption)
      setTextColor(style.muted)
      text = resources.getQuantityString(R.plurals.build_env_version_count, count, count)
    })
  }
  addView(heading, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
  val group = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    background = style.shape(style.card)
    setPadding(style.dp(12), 0, style.dp(12), 0)
  }
  addView(group, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
  return group
}

internal fun LinearLayout.addEnvironmentDivider(style: WorkspaceStyle? = null) {
  addView(MaterialDivider(context).apply {
    dividerColor = style?.line ?: MaterialColors.getColor(this, R.attr.colorOutlineVariant)
    if (style != null) dividerThickness = (style.dp(1) / 2).coerceAtLeast(1)
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
  }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
}

internal fun LinearLayout.addEnvironmentHint(@StringRes message: Int) {
  addView(MaterialTextView(context).apply {
    TextViewCompat.setTextAppearance(this, R.style.acs_ui_text_caption)
    setText(message)
    val padding = resources.getDimensionPixelSize(R.dimen.acs_ui_space_sm)
    setPadding(0, padding, 0, padding)
  }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
}

internal fun View.environmentBackground(@AttrRes colorAttr: Int, radiusDp: Float = 8f) {
  background = GradientDrawable().apply {
    setColor(MaterialColors.getColor(this@environmentBackground, colorAttr))
    cornerRadius = radiusDp * resources.displayMetrics.density
  }
}

internal fun ImageView.environmentIcon(style: WorkspaceStyle, tint: Int?, surface: Int) {
  imageTintList = tint?.let { ColorStateList.valueOf(it) }
  background = style.shape(surface, 12)
}

internal fun LayoutBuildEnvironmentVersionBinding.styleVersion(style: WorkspaceStyle) {
  root.minimumHeight = style.dp(if (versionIcon.isVisible) 66 else 56)
  versionTitle.setTextColor(style.ink)
  versionMeta.setTextColor(style.muted)
  versionMore.imageTintList = ColorStateList.valueOf(style.muted)
  style.button(versionAction, style.tint, style.hot)
}

internal fun LayoutBuildEnvironmentVersionBinding.environmentBadge(
    style: WorkspaceStyle, text: String, current: Boolean = false,
) {
  versionBadge.text = text
  versionBadge.isVisible = true
  versionBadge.setTextColor(if (current) style.ok else style.hot)
  versionBadge.background = style.shape(if (current) style.mint else style.tint, 12)
}

/** 三页共用日志结构，回调只提交到对应视图的生命周期，不保留已销毁页面。 */
internal class BuildEnvironmentLog(
    private val views: LayoutBuildEnvironmentLogBinding,
    private val owner: LifecycleOwner,
) {
  init {
    views.outputHeader.setOnClickListener { setExpanded(!views.outputScroll.isVisible) }
    setExpanded(false)
  }

  fun begin(title: String) {
    views.outputTitle.text = title
    views.outputTitle.setTextColor(MaterialColors.getColor(views.root, R.attr.colorOnSurfaceVariant))
    views.outputText.text = ""
    setExpanded(true)
  }

  fun end(title: String, success: Boolean) {
    views.outputTitle.text = title
    views.outputTitle.setTextColor(MaterialColors.getColor(views.root,
        if (success) R.attr.colorSuccess else R.attr.colorError))
    setExpanded(!success)
  }

  fun append(line: String) {
    owner.lifecycleScope.launch {
      views.outputText.append("$line\n")
      views.outputScroll.post { views.outputScroll.fullScroll(View.FOCUS_DOWN) }
    }
  }

  private fun setExpanded(expanded: Boolean) {
    views.outputScroll.isVisible = expanded
    views.outputToggleIcon.setImageResource(
        if (expanded) R.drawable.ic_chevron_down else R.drawable.ic_chevron_right)
    ViewCompat.setStateDescription(views.outputHeader, views.root.context.getString(
        if (expanded) R.string.build_env_expanded else R.string.build_env_collapsed))
  }
}
