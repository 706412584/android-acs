/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */

package com.tom.rv2ide.activities

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.annotation.IdRes
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import com.google.android.material.button.MaterialButton
import com.tom.rv2ide.R
import com.tom.rv2ide.app.EdgeToEdgeIDEActivity
import com.tom.rv2ide.databinding.ActivityBuildEnvironmentBinding
import com.tom.rv2ide.services.AssistantOverlayService
import com.tom.rv2ide.ui.WorkspaceStyle

/** SDK/JDK/工具链共用宿主。切标签只隐藏页面，不销毁正在输出日志的视图。 */
class BuildEnvironmentActivity : EdgeToEdgeIDEActivity() {

  internal enum class Page(@IdRes val tabId: Int, val tag: String) {
    SDK(R.id.build_environment_sdk, "sdk"),
    JDK(R.id.build_environment_jdk, "jdk"),
    TOOLS(R.id.build_environment_tools, "tools"),
  }

  internal val environmentStyle by lazy { WorkspaceStyle(this) }
  private lateinit var binding: ActivityBuildEnvironmentBinding
  private var page = Page.SDK
  private var operationRunning = false

  override var eteUpdateDecorViewPaddingInLandscape = false

  override fun bindLayout(): View {
    binding = ActivityBuildEnvironmentBinding.inflate(layoutInflater)
    ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
      val bars = insets.getInsets(
          WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
      view.updatePadding(left = bars.left, top = bars.top, right = bars.right, bottom = bars.bottom)
      insets
    }
    return binding.root
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    AssistantOverlayService.suppressWhileStarted(this, "build-environment")
    binding.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
    binding.tabIndicator.background = environmentStyle.shape(environmentStyle.fill, 2)
    binding.buildEnvironmentSdk.setOnClickListener { selectPage(Page.SDK) }
    binding.buildEnvironmentJdk.setOnClickListener { selectPage(Page.JDK) }
    binding.buildEnvironmentTools.setOnClickListener { selectPage(Page.TOOLS) }
    val tag = savedInstanceState?.getString(STATE_PAGE) ?: intent.getStringExtra(EXTRA_PAGE)
    selectPage(Page.entries.firstOrNull { it.tag == tag } ?: Page.SDK)
  }

  private fun selectPage(selected: Page) {
    val manager = supportFragmentManager
    val target = manager.findFragmentByTag(selected.tag)
    if (target == null || target.isHidden) {
      manager.beginTransaction().apply {
        setReorderingAllowed(true)
        for (other in Page.entries) {
          if (other != selected) manager.findFragmentByTag(other.tag)?.let { hide(it) }
        }
        if (target == null) {
          val fragment = when (selected) {
            Page.SDK -> SdkManagerFragment()
            Page.JDK -> JdkManagerFragment()
            Page.TOOLS -> ToolsManagerFragment()
          }
          add(R.id.build_environment_content, fragment, selected.tag)
        } else {
          show(target)
        }
      }.commitNow()
    }
    page = selected
    val style = environmentStyle
    for (item in Page.entries) {
      val button = binding.root.findViewById<MaterialButton>(item.tabId)
      val active = item == selected
      button.isChecked = active
      button.setTextColor(if (active) style.hot else style.muted)
      button.setTypeface(Typeface.DEFAULT, if (active) Typeface.BOLD else Typeface.NORMAL)
    }
    binding.tabIndicator.updateLayoutParams<ConstraintLayout.LayoutParams> {
      startToStart = selected.tabId
      endToEnd = selected.tabId
    }
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putString(STATE_PAGE, page.tag)
  }

  internal fun canStartOperation(): Boolean {
    if (!operationRunning) return true
    Toast.makeText(this, R.string.build_env_operation_running, Toast.LENGTH_SHORT).show()
    return false
  }

  internal suspend fun runOperation(block: suspend () -> Unit) {
    if (!canStartOperation()) return
    operationRunning = true
    try {
      block()
    } finally {
      operationRunning = false
    }
  }

  companion object {
    private const val EXTRA_PAGE = "build_environment_page"
    private const val STATE_PAGE = "selected_page"

    internal fun start(context: Context, page: Page) {
      context.startActivity(Intent(context, BuildEnvironmentActivity::class.java).putExtra(EXTRA_PAGE, page.tag))
    }
  }
}
