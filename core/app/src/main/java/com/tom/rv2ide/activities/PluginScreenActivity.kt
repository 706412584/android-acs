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
package com.tom.rv2ide.activities

import android.os.Bundle
import android.text.TextUtils
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import com.tom.rv2ide.R
import com.tom.rv2ide.app.EdgeToEdgeIDEActivity
import com.tom.rv2ide.plugins.host.PluginHostRuntime
import com.tom.rv2ide.ui.WorkspaceViews
import org.appdevforall.codeonthego.plugins.manager.fragment.PluginFragmentFactory
import org.appdevforall.codeonthego.plugins.services.IdeUIService
import org.slf4j.LoggerFactory

/**
 * 插件全屏页面宿主：只提供通用标题栏与容器，页面内容由插件 Fragment 实现。
 *
 * <p>与 `IdeUIService.openPluginScreen` 的契约配对：接收
 * `ACTION_OPEN_PLUGIN_SCREEN` 与 `EXTRA_PLUGIN_ID` / `EXTRA_FRAGMENT_CLASS_NAME` /
 * `EXTRA_TITLE`，按插件 id 取加载器并用 [PluginFragmentFactory] 挂载插件 Fragment。
 * 宿主不依赖任何具体插件类型（例如 Markdown 预览只是其中一个使用者）。
 */
class PluginScreenActivity : EdgeToEdgeIDEActivity() {

  private val log = LoggerFactory.getLogger(PluginScreenActivity::class.java)

  private var pluginId: String? = null
  private var fragmentClassName: String? = null
  private var screenTitle: String? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    pluginId = intent.getStringExtra(IdeUIService.EXTRA_PLUGIN_ID)
    fragmentClassName = intent.getStringExtra(IdeUIService.EXTRA_FRAGMENT_CLASS_NAME)
    screenTitle = intent.getStringExtra(IdeUIService.EXTRA_TITLE)

    val className = fragmentClassName
    val pluginClassLoader =
        pluginId?.takeIf { it.isNotBlank() }?.let { id ->
          PluginHostRuntime.getManager()?.getClassLoaderForPluginId(id)
        }
    if (pluginClassLoader != null && !className.isNullOrBlank()) {
      PluginFragmentFactory.registerPluginClassLoader(
          pluginId!!,
          pluginClassLoader,
          listOf(className),
      )
      // 在 super.onCreate 之前装好工厂，Activity 重建时恢复的插件 Fragment 也能实例化。
      supportFragmentManager.fragmentFactory =
          PluginFragmentFactory(supportFragmentManager.fragmentFactory)
    }
    super.onCreate(savedInstanceState)

    if (savedInstanceState != null) return

    if (pluginClassLoader == null || className.isNullOrBlank()) {
      log.warn(
          "Cannot open plugin screen: pluginId={} fragment={} (plugin missing or disabled)",
          pluginId,
          className,
      )
      showUnavailable()
      return
    }

    try {
      val fragment =
          supportFragmentManager.fragmentFactory.instantiate(
              classLoader,
              className,
          )
      supportFragmentManager
          .beginTransaction()
          .replace(R.id.plugin_screen_container, fragment, null)
          .commitNow()
    } catch (t: Throwable) {
      log.error("Failed to open plugin screen fragment {}", className, t)
      showUnavailable()
    }
  }

  override fun bindLayout(): View {
    val ui = WorkspaceViews(this)
    val root = ui.column().apply {
      fitsSystemWindows = true
      setBackgroundColor(ui.style.page)
    }
    val header = ui.line().apply {
      setPaddingRelative(0, ui.dp(6), ui.dp(17), ui.dp(6))
    }
    header.addView(
        ui.icon(R.drawable.ic_arrow_back, R.string.back) {
          onBackPressedDispatcher.onBackPressed()
        })
    val title =
        ui.label(
            screenTitle?.takeIf { it.isNotBlank() } ?: getString(R.string.plugin_screen_title),
            21,
            ui.style.ink,
            true,
        ).apply {
          maxLines = 1
          ellipsize = TextUtils.TruncateAt.END
        }
    header.addView(title, ui.weight())
    root.addView(header)

    val container =
        FrameLayout(this).apply {
          id = R.id.plugin_screen_container
        }
    root.addView(container, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
    return root
  }

  private fun showUnavailable() {
    Toast.makeText(this, R.string.plugin_screen_unavailable, Toast.LENGTH_SHORT).show()
    finish()
  }
}
