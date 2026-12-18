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
package com.tom.rv2ide.plugins.host

import android.content.ComponentCallbacks
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate
import com.tom.rv2ide.app.BaseApplication
import com.tom.rv2ide.editor.decoration.EditorDecorationRegistry
import com.tom.rv2ide.eventbus.events.editor.ColorSchemeInvalidatedEvent
import java.util.concurrent.atomic.AtomicBoolean
import org.appdevforall.codeonthego.plugins.manager.core.PluginManager
import org.greenrobot.eventbus.EventBus
import org.slf4j.LoggerFactory

/**
 * 01 P2：把已启用插件提供的 [org.appdevforall.codeonthego.plugins.extensions.EditorDecorationProvider]
 * 与当前深浅色主题推入 [EditorDecorationRegistry]，并通知已打开编辑器重绘。
 *
 * <p>依赖方向与 CoGo 相同：app 层同时依赖插件管理器与编辑器模块，低层编辑器只读注册表。
 * [init] 额外注册 [ComponentCallbacks] 监听系统/应用日夜切换，切主题后立即刷新装饰颜色；
 * 插件加载/启用/禁用/卸载时由 `PluginHostRuntime` 调用 [refresh]。
 */
object EditorDecorationBridge {

  private val log = LoggerFactory.getLogger(EditorDecorationBridge::class.java)

  private val registered = AtomicBoolean(false)

  private var lastNightMode = Int.MIN_VALUE

  /** 一次性初始化：注册主题变化监听并做首次 [refresh]。可重复调用。 */
  @JvmStatic
  fun init() {
    if (registered.compareAndSet(false, true)) {
      try {
        val app = BaseApplication.getBaseInstance()
        if (app == null) {
          registered.set(false)
        } else {
          lastNightMode = app.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
          app.registerComponentCallbacks(
              object : ComponentCallbacks {
                override fun onConfigurationChanged(newConfig: Configuration) {
                  val night = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK
                  if (night != lastNightMode) {
                    lastNightMode = night
                    refresh()
                  }
                }

                @Deprecated("Deprecated in Java")
                override fun onLowMemory() {}
              })
        }
      } catch (t: Throwable) {
        registered.set(false)
        log.error("Failed to register editor decoration theme listener", t)
      }
    }
    refresh()
  }

  /** 重新收集装饰提供者与当前主题，并让已打开编辑器重算高亮。 */
  @JvmStatic
  fun refresh() {
    try {
      val providers =
          PluginManager.getInstance()?.getEnabledEditorDecorationProviders() ?: emptyList()
      EditorDecorationRegistry.isDark = isDarkTheme()
      EditorDecorationRegistry.update(providers)
      EventBus.getDefault().post(ColorSchemeInvalidatedEvent())
    } catch (t: Throwable) {
      log.error("Failed to refresh editor decoration providers", t)
    }
  }

  private fun isDarkTheme(): Boolean {
    when (AppCompatDelegate.getDefaultNightMode()) {
      AppCompatDelegate.MODE_NIGHT_YES -> return true
      AppCompatDelegate.MODE_NIGHT_NO -> return false
    }
    val app = BaseApplication.getBaseInstance() ?: return false
    val uiMode = app.resources.configuration.uiMode
    return (uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
  }
}
