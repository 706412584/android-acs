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

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.tom.rv2ide.utils.Environment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.appdevforall.codeonthego.plugins.manager.core.PluginManager
import org.greenrobot.eventbus.EventBus
import org.slf4j.LoggerFactory
import java.io.File
import java.lang.ref.WeakReference

/**
 * 插件宿主初始化（01 P0）：构造 PluginManager、追踪前台 Activity、注入路径白名单，
 * 并在后台加载已安装插件。ACS 无 Koin，按单例模式装配。
 */
object PluginHostRuntime {
  private val log = LoggerFactory.getLogger(PluginHostRuntime::class.java)

  @Volatile private var foreground: WeakReference<Activity>? = null

  @Volatile private var initialized = false

  @Volatile private var manager: PluginManager? = null

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  fun initialize(app: Application) {
    if (initialized) return
    synchronized(this) {
      if (initialized) return
      try {
        app.registerActivityLifecycleCallbacks(
          object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(
              activity: Activity,
              savedInstanceState: Bundle?,
            ) {}

            override fun onActivityStarted(activity: Activity) {}

            override fun onActivityResumed(activity: Activity) {
              foreground = WeakReference(activity)
            }

            override fun onActivityPaused(activity: Activity) {}

            override fun onActivityStopped(activity: Activity) {}

            override fun onActivitySaveInstanceState(
              activity: Activity,
              outState: Bundle,
            ) {}

            override fun onActivityDestroyed(activity: Activity) {
              if (foreground?.get() === activity) foreground = null
            }
          },
        )

        val mgr = PluginManager.getInstance(app, EventBus.getDefault(), AppPluginLogger())
        mgr.setActivityProvider { currentActivity() }
        mgr.setPathValidator(hostPathValidator(app))
        // 01 P4：强制插件 min/max_ide_version（宿主版本取应用 versionName，如 1.0.0+gh.r05-local）。
        mgr.setHostVersion(
          runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }
            .getOrNull() ?: "1.0.0",
        )
        // 06 阶段 4：插件贡献/卸载 `.cgt` 模板后重载向导模板列表（修复 CoGo 无调用点）。
        mgr.setTemplateReloadListener {
          com.tom.rv2ide.templates.android.TemplateRegistry
            .reloadExternal()
        }
        // 01 P1：插件片段贡献接入补全（禁用/卸载/启用时刷新）。
        mgr.setSnippetRefreshListener { pluginId -> PluginSnippetBridge.refreshPlugin(pluginId) }
        // 01 P1：插件终端服务桥（在可见 Termux 会话里运行插件命令）。
        PluginTerminalLauncher.initialize(app)
        // 插件 Ubuntu 服务桥（proot 一次性命令与插件私有常驻服务，独立于全局 UbuntuServiceManager）。
        PluginUbuntuServiceHost.initialize(app)
        // 01 P1：插件语法贡献（tree-sitter 高亮）按启用列表同步注册/卸载。
        mgr.setLanguageContributionsListener {
          PluginLanguageSupport.refresh(mgr.getEnabledLanguageContributions())
          // 01 P2：装饰提供者与插件动作键位随插件状态变化刷新。
          EditorDecorationBridge.refresh()
          com.tom.rv2ide.shortcuts.KeymapHolder
            .refreshPluginLayers()
        }
        manager = mgr
        if (com.tom.rv2ide.utils.EditorPresence
            .getLive() != null
        ) {
          PluginEditorProvider.attach()
        }
        // 01 P2：初始化编辑器装饰桥（主题监听 + 首次刷新）。
        EditorDecorationBridge.init()
        // 09 阶段 1/2：发布 LLM 后端与工具来源宿主服务，安装插件后端协议路由。
        com.tom.rv2ide.artificial.agent.plugins.PluginAiRuntime
          .initialize()
        initialized = true
        scope.launch {
          // 04 Phase 4：插件文档贡献写入 documentation.db；先把库装好再加载插件，
          // 否则首次加载时插件的 tooltip/Tier3 文档会因库尚未就绪而跳过。
          runCatching {
            com.tom.rv2ide.documentation.DocumentationDbInstaller
              .ensureInstalled(app)
          }.onFailure { log.warn("Documentation db install before plugin load failed", it) }
          runCatching { mgr.loadPlugins() }
            .onSuccess {
              PluginSnippetBridge.syncAll()
              PluginLanguageSupport.refresh(mgr.getEnabledLanguageContributions())
              EditorDecorationBridge.refresh()
              com.tom.rv2ide.shortcuts.KeymapHolder
                .refreshPluginLayers()
              // 01 P1：插件构建动作在加载后注册进工具栏（插件异步加载完成时编辑器可能已在前台）。
              (currentActivity() as? org.appdevforall.codeonthego.plugins.manager.ui.PluginToolbarHost)
                ?.refreshPluginToolbarActions()
              log.info("Plugins loaded: {} installed", mgr.getAllPlugins().size)
            }.onFailure { log.warn("Failed to load plugins", it) }
        }
      } catch (t: Throwable) {
        log.error("Plugin host initialization failed", t)
      }
    }
  }

  /** 已初始化的管理器；尚未初始化时返回 null。 */
  fun getManager(): PluginManager? = manager ?: PluginManager.getInstance()

  private fun currentActivity(): Activity? {
    val activity = foreground?.get() ?: return null
    if (activity.isFinishing || activity.isDestroyed) return null
    return activity
  }

  private fun hostPathValidator(app: Application): PluginManager.PluginPathValidator {
    val roots =
      listOfNotNull(
        Environment.ANDROIDIDE_HOME,
        Environment.PROJECTS_DIR,
        Environment.HOME,
        app.filesDir,
        app.cacheDir,
        app.noBackupFilesDir,
        app.getExternalFilesDir(null),
      )
    return object : PluginManager.PluginPathValidator {
      override fun isPathAllowed(path: File): Boolean {
        val target = runCatching { path.canonicalPath }.getOrElse { path.absolutePath }
        return roots.any { root ->
          val rootPath = runCatching { root.canonicalPath }.getOrElse { root.absolutePath }
          target == rootPath || target.startsWith(rootPath + File.separator)
        }
      }

      override fun getAllowedPaths(): List<String> = roots.map { it.absolutePath }
    }
  }
}
