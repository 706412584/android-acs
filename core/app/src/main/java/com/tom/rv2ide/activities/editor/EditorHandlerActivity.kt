/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.activities.editor

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.TextUtils
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup.LayoutParams
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.PopupMenu
import android.widget.Toast
import androidx.appcompat.view.menu.MenuBuilder
import androidx.collection.MutableIntObjectMap
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.GravityCompat
import androidx.lifecycle.lifecycleScope
import com.blankj.utilcode.util.ImageUtils
import com.tom.rv2ide.R.string
import com.tom.rv2ide.actions.ActionData
import com.tom.rv2ide.actions.ActionItem.Location.EDITOR_TOOLBAR
import com.tom.rv2ide.actions.ActionsRegistry.Companion.getInstance
import com.tom.rv2ide.actions.FillMenuParams
import com.tom.rv2ide.actions.build.QuickBuildAction
import com.tom.rv2ide.actions.commands.CommandContext
import com.tom.rv2ide.actions.internal.DefaultActionsRegistry
import com.tom.rv2ide.artificial.agent.EditorSessionRegistry
import com.tom.rv2ide.commands.Dismissible
import com.tom.rv2ide.commands.EditorDismissOrder
import com.tom.rv2ide.commands.EditorFileOpener
import com.tom.rv2ide.commands.FileSearchController
import com.tom.rv2ide.commands.FileTreeSearchDismissible
import com.tom.rv2ide.commands.SidebarNavigator
import com.tom.rv2ide.deeplink.DeepLinkMetrics
import com.tom.rv2ide.deeplink.DeepLinkOpenRequest
import com.tom.rv2ide.deeplink.DeepLinkOutcome
import com.tom.rv2ide.deeplink.DeepLinkProjectLookup
import com.tom.rv2ide.deeplink.DeepLinkRequest
import com.tom.rv2ide.deeplink.PendingDeepLinkOpen
import com.tom.rv2ide.deeplink.PendingFileRequest
import com.tom.rv2ide.deeplink.getDeepLinkRequest
import com.tom.rv2ide.deeplink.getPendingFileRequest
import com.tom.rv2ide.deeplink.projectsRoot
import com.tom.rv2ide.deeplink.resolveDeepLinkProject
import com.tom.rv2ide.editor.language.treesitter.CppLang
import com.tom.rv2ide.editor.language.treesitter.DartLanguage
import com.tom.rv2ide.editor.language.treesitter.JavaLanguage
import com.tom.rv2ide.editor.language.treesitter.JsonLanguage
import com.tom.rv2ide.editor.language.treesitter.KotlinLanguage
import com.tom.rv2ide.editor.language.treesitter.LogLanguage
import com.tom.rv2ide.editor.language.treesitter.TSLanguageRegistry
import com.tom.rv2ide.editor.language.treesitter.TypeScriptLanguage
import com.tom.rv2ide.editor.language.treesitter.XMLLanguage
import com.tom.rv2ide.editor.schemes.IDEColorSchemeProvider
import com.tom.rv2ide.editor.ui.IDEEditor
import com.tom.rv2ide.eventbus.events.editor.DocumentChangeEvent
import com.tom.rv2ide.eventbus.events.editor.DocumentSaveEvent
import com.tom.rv2ide.eventbus.events.file.FileRenameEvent
import com.tom.rv2ide.idetooltips.ToolTipManager
import com.tom.rv2ide.idetooltips.TooltipCategory
import com.tom.rv2ide.idetooltips.TooltipTag
import com.tom.rv2ide.idetooltips.displayTooltipOnLongPress
import com.tom.rv2ide.interfaces.IEditorHandler
import com.tom.rv2ide.models.FileExtension
import com.tom.rv2ide.models.OpenedFile
import com.tom.rv2ide.models.OpenedFilesCache
import com.tom.rv2ide.models.Position
import com.tom.rv2ide.models.Range
import com.tom.rv2ide.models.SaveResult
import com.tom.rv2ide.plugins.host.PluginEditorProvider
import com.tom.rv2ide.plugins.host.PluginHostRuntime
import com.tom.rv2ide.projects.internal.ProjectManagerImpl
import com.tom.rv2ide.shortcuts.KeyDispatchRequest
import com.tom.rv2ide.shortcuts.KeymapHolder
import com.tom.rv2ide.shortcuts.ShortcutContext
import com.tom.rv2ide.shortcuts.hasVisibleModal
import com.tom.rv2ide.shortcuts.reloadKeymap
import com.tom.rv2ide.tasks.executeAsync
import com.tom.rv2ide.templates.preferences.WizardPreferences
import com.tom.rv2ide.tooling.api.messages.result.TaskExecutionResult
import com.tom.rv2ide.ui.CodeEditorView
import com.tom.rv2ide.utils.DialogUtils.newYesNoDialog
import com.tom.rv2ide.utils.EditorPresence
import com.tom.rv2ide.utils.IntentUtils.openImage
import com.tom.rv2ide.utils.UniqueNameBuilder
import com.tom.rv2ide.utils.flashError
import com.tom.rv2ide.utils.flashInfo
import com.tom.rv2ide.utils.flashSuccess
import com.tom.rv2ide.utils.isDeepLinkTargetOfOpenProject
import com.tom.rv2ide.utils.resolveWithinDirectory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.appdevforall.codeonthego.plugins.manager.fragment.PluginFragmentFactory
import org.appdevforall.codeonthego.plugins.manager.ui.PluginEditorTabHost
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.collections.set

/**
 * Base class for EditorActivity. Handles logic for working with file editors.
 *
 * @author Akash Yadav
 */
open class EditorHandlerActivity :
  ProjectHandlerActivity(),
  IEditorHandler,
  org.appdevforall.codeonthego.plugins.manager.ui.PluginToolbarHost,
  PluginEditorTabHost {
  /**
   * 01 P1：插件服务（IdeUIService）请求重建工具栏时，重建插件构建动作并刷新菜单。
   */
  override fun refreshPluginToolbarActions() {
    runOnUiThread {
      com.tom.rv2ide.utils.EditorActivityActions
        .refreshPluginBuildActions(this)
      invalidateOptionsMenu()
    }
  }

  /**
   * 插件标签页宿主（`IdeUIService.openEditorTab`）：把插件 Fragment 挂进编辑器标签栏，
   * 与代码编辑器文件标签共用同一套 `editorContainer` / `tabs` / `openedFiles` 槽位。
   *
   * <p>插件标签在 `editorContainer` 里放一个 [PluginTabContainer]，`getEditorAtIndex` 对它
   * 返回 null，所以所有文件读写/保存/语言服务路径都会自然跳过它；视图索引、TabLayout 索引
   * 与 `EditorViewModel` 文件槽位仍保持一一对应。同一 `pluginId + tabId`（或同一文件）再次
   * 打开时只聚焦已有标签。
   */
  override fun openPluginTab(
    pluginId: String,
    fragmentClassName: String,
    title: String,
    tabId: String?,
    file: File?,
  ): Boolean {
    if (pluginId.isBlank() || fragmentClassName.isBlank()) return false
    val normalizedFile = file?.let { runCatching { it.canonicalFile }.getOrDefault(it) }
    val stableKey =
      tabId?.takeIf { it.isNotBlank() }
        ?: normalizedFile?.let { "file:${it.absolutePath}" }
        ?: "fragment:$fragmentClassName"

    val existing = findPluginTab(pluginId, stableKey)
    if (existing != null) {
      val index = content.editorContainer.indexOfChild(existing)
      if (index >= 0) {
        val existingTab = content.tabs.getTabAt(index)
        if (existingTab != null && !existingTab.isSelected) existingTab.select()
        editorViewModel.setCurrentFile(index, editorViewModel.getOpenedFile(index))
        editorViewModel.displayedFileIndex = index
        editorViewModel.startDrawerOpened = false
        invalidateOptionsMenu()
        return true
      }
    }

    val manager = PluginHostRuntime.getManager() ?: return false
    val classLoader = manager.getClassLoaderForPluginId(pluginId) ?: return false
    val currentFactory = supportFragmentManager.fragmentFactory
    if (currentFactory !is PluginFragmentFactory) {
      supportFragmentManager.fragmentFactory = PluginFragmentFactory(currentFactory)
    }
    PluginFragmentFactory.registerPluginClassLoader(
      pluginId,
      classLoader,
      listOf(fragmentClassName),
    )
    val fragment =
      try {
        supportFragmentManager.fragmentFactory.instantiate(classLoader, fragmentClassName)
      } catch (t: Throwable) {
        log.error("Failed to instantiate plugin tab fragment {}", fragmentClassName, t)
        return false
      }

    val position = editorViewModel.getOpenedFileCount()
    if (content.editorContainer.childCount != position || content.tabs.tabCount != position) {
      log.warn(
        "Editor tab state out of sync before opening plugin tab: views={} tabs={} files={}",
        content.editorContainer.childCount,
        content.tabs.tabCount,
        position,
      )
    }

    val tabTag = "plugin-tab:$pluginId:${stableKey.hashCode()}:${System.nanoTime()}"
    val container =
      PluginTabContainer(this).apply {
        id = View.generateViewId()
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        this.pluginId = pluginId
        this.stableKey = stableKey
        this.fragmentClassName = fragmentClassName
        this.fragmentTag = tabTag
        this.associatedFile = normalizedFile
      }
    val tabFile = normalizedFile ?: File("plugin-tab:$pluginId:$stableKey")
    content.editorContainer.addView(container)
    val tab =
      content.tabs
        .newTab()
        .setText(title.ifBlank { fragmentClassName.substringAfterLast('.') })
        .setIcon(
          ResourcesCompat.getDrawable(
            resources,
            if (normalizedFile != null) {
              FileExtension.Factory.forFile(normalizedFile).icon
            } else {
              com.tom.rv2ide.R.drawable.ic_extensions
            },
            theme,
          ),
        )
    content.tabs.addTab(tab)
    editorViewModel.addFile(tabFile)

    try {
      supportFragmentManager
        .beginTransaction()
        .add(container.id, fragment, tabTag)
        .commitNow()
    } catch (t: Throwable) {
      log.error("Failed to attach plugin tab fragment {}", fragmentClassName, t)
      content.tabs.removeTabAt(position)
      editorViewModel.removeFile(position)
      content.editorContainer.removeView(container)
      return false
    }

    val createdTab = content.tabs.getTabAt(position)
    if (createdTab != null && !createdTab.isSelected) createdTab.select()
    editorViewModel.setCurrentFile(position, tabFile)
    editorViewModel.displayedFileIndex = position
    editorViewModel.startDrawerOpened = false
    invalidateOptionsMenu()
    return true
  }

  private fun getPluginTabAt(index: Int): PluginTabContainer? {
    if (index < 0) return null
    return content.editorContainer.getChildAt(index) as? PluginTabContainer
  }

  private fun findPluginTab(
    pluginId: String,
    stableKey: String,
  ): PluginTabContainer? {
    val container = content.editorContainer
    for (i in 0 until container.childCount) {
      val child = container.getChildAt(i) as? PluginTabContainer ?: continue
      if (child.pluginId == pluginId && child.stableKey == stableKey) return child
    }
    return null
  }

  private fun detachPluginTab(container: PluginTabContainer) {
    val fragment = supportFragmentManager.findFragmentByTag(container.fragmentTag)
    if (fragment == null) return
    runCatching {
      supportFragmentManager.beginTransaction().remove(fragment).commitNowAllowingStateLoss()
    }.onFailure {
      log.warn("Failed to remove plugin tab fragment {}", container.fragmentClassName, it)
    }
  }

  /** 当前应写入 `openedFiles` 缓存的选中文件（跳过插件标签的预览文件）。 */
  private fun currentCodeFileForCache(): File? {
    getCurrentEditor()?.editor?.file?.let { return it }
    val current = editorViewModel.getCurrentFile()
    if (current != null && getEditorForFile(current) != null) return current
    return editorViewModel.getOpenedFiles().firstOrNull { getEditorForFile(it) != null }
  }

  protected val isOpenedFilesSaved = AtomicBoolean(false)

  override fun doOpenFile(
    file: File,
    selection: Range?,
  ) {
    openFileAndSelect(file, selection)
  }

  override fun doCloseAll(runAfter: () -> Unit) {
    closeAll(runAfter)
  }

  override fun provideCurrentEditor(): CodeEditorView? = getCurrentEditor()

  override fun provideEditorAt(index: Int): CodeEditorView? = getEditorAtIndex(index)

  override fun preDestroy() {
    super.preDestroy()
    EditorPresence.clear(this)
    if (EditorPresence.getLive() == null) PluginEditorProvider.detach()
    EditorSessionRegistry.unbind(this)

    // 语法高亮注册表是**进程级**的：多标签页下关一个标签不能把它清掉，否则其它标签
    // 全部失去高亮。只有最后一个会话关闭（或进程退出）时才销毁。
    if (!abortedOnCreateForDeepLink &&
      ProjectManagerImpl.getInstance().allSessions().isEmpty()
    ) {
      TSLanguageRegistry.instance.destroy()
    }

    editorViewModel.removeAllFiles()
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    mBuildEventListener.setActivity(this)
    // 先记住已登记的编辑器：若 super.onCreate 因深链转发提前 finish 本实例，
    // 不能让这次临时绑定把真正存活的编辑器挤掉。
    val previousEditor = EditorSessionRegistry.get()
    EditorSessionRegistry.bind(this)
    super.onCreate(savedInstanceState)
    if (abortedOnCreateForDeepLink) {
      if (previousEditor != null) {
        EditorSessionRegistry.bind(previousEditor)
      } else {
        EditorSessionRegistry.unbind(this)
      }
      return
    }
    // 深链转发分支会在 super.onCreate 内 finish() 当前实例，此时不要覆盖真正存活的编辑器登记。
    if (!isFinishing && !isDestroyed) {
      EditorPresence.set(this)
      PluginEditorProvider.attach()
    }

    editorViewModel._displayedFile.observe(this) {
      this.content.editorContainer.displayedChild = it
    }
    editorViewModel._startDrawerOpened.observe(this) { opened ->
      this.binding.editorDrawerLayout.apply {
        if (opened) openDrawer(GravityCompat.START) else closeDrawer(GravityCompat.START)
      }
    }

    editorViewModel._filesModified.observe(this) { invalidateOptionsMenu() }
    editorViewModel._filesSaving.observe(this) { invalidateOptionsMenu() }

    editorViewModel.observeFiles(this) {
      // rewrite the cached files index if there are any opened files
      val currentFile =
        currentCodeFileForCache()?.absolutePath
          ?: run {
            editorViewModel.writeOpenedFiles(null)
            editorViewModel.openedFilesCache = null
            return@observeFiles
          }
      getOpenedFiles().also {
        val cache = OpenedFilesCache(currentFile, it)
        editorViewModel.writeOpenedFiles(cache)
        editorViewModel.openedFilesCache = cache
      }
    }

    executeAsync {
      TSLanguageRegistry.instance.register(JavaLanguage.TS_TYPE, JavaLanguage.FACTORY)
      TSLanguageRegistry.instance.register(KotlinLanguage.TS_TYPE_KT, KotlinLanguage.FACTORY)
      TSLanguageRegistry.instance.register(KotlinLanguage.TS_TYPE_KTS, KotlinLanguage.FACTORY)
      TSLanguageRegistry.instance.register(CppLang.TS_TYPE_CPP, CppLang.FACTORY)
      TSLanguageRegistry.instance.register(CppLang.TS_TYPE_C, CppLang.FACTORY)
      TSLanguageRegistry.instance.register(CppLang.TS_TYPE_H, CppLang.FACTORY)
      TSLanguageRegistry.instance.register(CppLang.TS_TYPE_HPP, CppLang.FACTORY)
      TSLanguageRegistry.instance.register(LogLanguage.TS_TYPE, LogLanguage.FACTORY)
      TSLanguageRegistry.instance.register(JsonLanguage.TS_TYPE, JsonLanguage.FACTORY)
      TSLanguageRegistry.instance.register(XMLLanguage.TS_TYPE, XMLLanguage.FACTORY)
      // Dart（Flutter）与 TypeScript/JavaScript（RN）——语法库随 APK 打包，
      // 见 DartLanguage / TypeScriptLanguage 的类注释（Maven 上没有这两个语法包）。
      TSLanguageRegistry.instance.register(DartLanguage.TS_TYPE, DartLanguage.FACTORY)
      for (extension in TypeScriptLanguage.TS_EXTENSIONS + TypeScriptLanguage.TSX_EXTENSIONS) {
        val factory = TypeScriptLanguage.factoryFor(extension) ?: continue
        TSLanguageRegistry.instance.register(extension, factory)
      }
      IDEColorSchemeProvider.initIfNeeded()
    }

    reloadKeymap(KeymapHolder.store)
  }

  override fun dispatchKeyEvent(event: KeyEvent): Boolean {
    val handled =
      KeymapHolder.dispatcher.dispatch(
        event,
        KeyDispatchRequest(
          screen = ShortcutContext.EDITOR,
          hasModal = hasVisibleModal(),
          focusIsTextInput = currentFocus is EditText,
        ),
      ) {
        CommandContext(createToolbarActionData(), commandCapabilities())
      }
    // 未命中任何命令时透传，不吞键。
    return handled || super.dispatchKeyEvent(event)
  }

  /** 构造本次按键分发可用的宿主能力（侧栏 / 底部面板 / 打开文件 / 文件搜索 / Esc 关闭链）。 */
  private fun commandCapabilities(): List<Any> {
    val sidebar = EditorSidebarNavigator(this)
    val bottomPanel = EditorBottomPanelController(this)
    val fileOpener = EditorFileOpener { file -> openFileAndSelect(file, null) }
    val fileSearch = EditorFileSearchController(this)
    return listOf(sidebar, bottomPanel, fileOpener, fileSearch) + editorDismissibles(sidebar, fileSearch)
  }

  /**
   * 编辑器屏的 [Dismissible] 列表，顺序为 Esc 关闭顺序。
   *
   * <p>抽屉开着时抽屉条目排在编辑器条目前面（抽屉盖住编辑器）；底部面板永远最后。
   */
  private fun editorDismissibles(
    sidebar: SidebarNavigator,
    fileSearch: FileSearchController,
  ): List<Dismissible> {
    val editorEntries =
      listOf(
        object : Dismissible {
          override val isShowing: Boolean
            get() = getCurrentEditor()?.editor?.isShowingPopupWindow == true

          override fun dismiss() {
            getCurrentEditor()?.editor?.ensureWindowsDismissed()
          }
        },
        object : Dismissible {
          override val isShowing: Boolean
            get() = getCurrentEditor()?.isSearchOptionsShowing == true

          override fun dismiss() {
            getCurrentEditor()?.dismissSearchOptions()
          }
        },
        object : Dismissible {
          override val isShowing: Boolean
            get() = getCurrentEditor()?.isSearchActive == true

          override fun dismiss() {
            getCurrentEditor()?.endSearch()
          }
        },
      )
    val drawerEntries =
      listOf(
        FileTreeSearchDismissible(sidebar, fileSearch),
        object : Dismissible {
          override val isShowing: Boolean
            get() = binding.editorDrawerLayout.isDrawerOpen(GravityCompat.START)

          override fun dismiss() {
            binding.editorDrawerLayout.closeDrawer(GravityCompat.START)
            editorViewModel.startDrawerOpened = false
          }
        },
      )
    val screenEntries =
      listOf(
        object : Dismissible {
          override val isShowing: Boolean
            get() = content.bottomSheet.isExpanded

          override fun dismiss() {
            content.bottomSheet.collapse()
          }
        },
      )
    val order = EditorDismissOrder(editorEntries, drawerEntries, screenEntries)
    return if (binding.editorDrawerLayout.isDrawerOpen(GravityCompat.START)) {
      order.whileDrawerOpen()
    } else {
      order.whileDrawerClosed()
    }
  }

  override fun onPause() {
    super.onPause()

    // if the user manually closes the project, this will be true
    // in this case, don't overwrite the already saved cache
    if (!isOpenedFilesSaved.get()) {
      saveOpenedFiles()
    }
  }

  override fun onResume() {
    super.onResume()
    // 重申存活登记：回到前台时重新成为可交接的编辑器实例。
    EditorPresence.set(this)
    PluginEditorProvider.attach()
    isOpenedFilesSaved.set(false)
    // 拾取在编辑器之外（例如终端）对键位文件的修改。
    reloadKeymap(KeymapHolder.store)
  }

  override fun saveOpenedFiles() {
    writeOpenedFilesCache(getOpenedFiles(), currentCodeFileForCache())
  }

  /**
   * 项目标签切换完成后调用。
   *
   * <p>`onStart` 会从新项目的 `.acside` 缓存恢复文件；在此之前必须清掉「已保存」标记，
   * 否则切回该标签时 `onPause` 会以为缓存已写过而跳过落盘（`isOpenedFilesSaved`）。
   * 同时清空内存中的缓存对象，强制下一次 `getOrReadOpenedFilesCache` 重新读盘。
   */
  internal fun onProjectSwitched() {
    isOpenedFilesSaved.set(false)
    editorViewModel.openedFilesCache = null
    // 让上一个项目可能还在途中的缓存读取作废，否则它会把旧项目的文件恢复进来。
    editorViewModel.invalidateCacheReads()
  }

  /**
   * 项目标签切换后恢复新项目的打开文件。
   *
   * <p>切换不重建 Activity，因此 `onStart` 不会再次触发；这里显式走一遍与 `onStart`
   * 相同的恢复路径。`openFileAndGetIndex` 对已打开文件是幂等的，重复调用安全。
   */
  internal fun restoreOpenedFilesForCurrentProject() {
    try {
      // 显式传当前项目目录：读取是异步的，不能在协程里才去问全局 projectDir。
      editorViewModel.getOrReadOpenedFilesCache(editorViewModel.projectDir) {
        onReadOpenedFilesCache(it)
      }
      editorViewModel.openedFilesCache = null
    } catch (err: Throwable) {
      log.error("Failed to reopen recently opened files", err)
    }
  }

  private fun writeOpenedFilesCache(
    openedFiles: List<OpenedFile>,
    selectedFile: File?,
  ) {
    if (selectedFile == null || openedFiles.isEmpty()) {
      editorViewModel.writeOpenedFiles(null)
      editorViewModel.openedFilesCache = null
      log.debug("[onPause] No opened files. Opened files cache reset to null.")
      isOpenedFilesSaved.set(true)
      return
    }

    val cache = OpenedFilesCache(selectedFile = selectedFile.absolutePath, allFiles = openedFiles)

    editorViewModel.writeOpenedFiles(cache)
    editorViewModel.openedFilesCache = if (!isDestroying) cache else null
    log.debug("[onPause] Opened files cache reset to {}", editorViewModel.openedFilesCache)
    isOpenedFilesSaved.set(true)
  }

  override fun onStart() {
    super.onStart()

    try {
      editorViewModel.getOrReadOpenedFilesCache(editorViewModel.projectDir) {
        onReadOpenedFilesCache(it)
      }
      editorViewModel.openedFilesCache = null
    } catch (err: Throwable) {
      log.error("Failed to reopen recently opened files", err)
    }
  }

  private fun onReadOpenedFilesCache(cache: OpenedFilesCache?) {
    if (cache != null) {
      cache.allFiles.forEach { file -> openFile(File(file.filePath), file.selection) }
      openFile(File(cache.selectedFile))
    }
    // 已同步项目的标签切换恢复文件后再应用深链文件请求，避免被缓存选中的文件覆盖。
    applyPendingDeepLinkFileRequestIfAny()
  }

  override fun onPrepareOptionsMenu(menu: Menu): Boolean {
    prepareOptionsMenu(menu)
    return true
  }

  @SuppressLint("RestrictedApi")
  override fun onCreateOptionsMenu(menu: Menu): Boolean {
    if (menu is MenuBuilder) {
      menu.setOptionalIconsVisible(true)
    }

    val data = createToolbarActionData()
    getInstance().fillMenu(FillMenuParams(data, EDITOR_TOOLBAR, menu))
    menu
      .add(Menu.NONE, com.tom.rv2ide.R.id.action_project_tabs, Menu.NONE, com.tom.rv2ide.R.string.acs_ui_project_tabs)
      .setCheckable(true)
      .setOnMenuItemClickListener {
        toggleProjectTabs()
        true
      }.setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
    return true
  }

  open fun prepareOptionsMenu(menu: Menu) {
    val data = createToolbarActionData()
    val actions = getInstance().getActions(EDITOR_TOOLBAR)
    // 01 P1：插件可通过 BuildActionExtension.toolbarActionsToHide() / UIExtension 隐藏
    // 允许隐藏的构建工具栏动作（PluginBuildActionManager 只放行 BUILD_HIDEABLE 白名单）。
    val hiddenActionIds =
      org.appdevforall.codeonthego.plugins.manager.build.PluginBuildActionManager
        .getInstance()
        .getHiddenActionIds() +
        org.appdevforall.codeonthego.plugins.manager.ui.PluginUiActionManager
          .getHiddenActionIds()
    actions.forEach { (_, action) ->
      menu.findItem(action.itemId)?.let { item ->
        action.prepare(data)

        item.isVisible = action.visible && action.id !in hiddenActionIds
        item.isEnabled = action.enabled
        item.title = action.label

        item.icon =
          action.icon?.apply {
            colorFilter = action.createColorFilter(data)
            alpha = if (action.enabled) 255 else 76
          }

        var showAsAction = action.getShowAsActionFlags(data)
        if (showAsAction == -1) {
          showAsAction =
            if (action.icon != null) {
              MenuItem.SHOW_AS_ACTION_IF_ROOM
            } else {
              MenuItem.SHOW_AS_ACTION_NEVER
            }
        }

        if (!action.enabled) {
          showAsAction = MenuItem.SHOW_AS_ACTION_NEVER
        }

        item.setShowAsAction(showAsAction)

        action.createActionView(data)?.let { item.actionView = it }

        // 02 Quick Build：闪电按钮是分裂按钮——长按打开 Quick Build / Restart session / Help
        // 下拉菜单，而不是普通 tooltip（见 showQuickBuildDropdownMenu）。
        if (action.id == QuickBuildAction.ID) {
          hookQuickBuildLongPress(action.itemId)
        } else if (action is com.tom.rv2ide.actions.build.QuickRunWithCancellationAction) {
          val toolbar = content.editorToolbar
          toolbar.post {
            toolbar.findViewById<View>(action.itemId)?.setOnLongClickListener { anchor ->
              if (editorViewModel.isBuildInProgress) return@setOnLongClickListener false
              ToolTipManager.showTooltipOrElse(this, anchor, TooltipCategory.IDE, TooltipTag.MAIN_BUILD) {
                if (!isFinishing && !isDestroyed) {
                  com.tom.rv2ide.ui
                    .WorkspaceViews(this)
                    .showRunHelp(anchor)
                }
              }
              true
            }
          }
        } else if (action is com.tom.rv2ide.actions.build.ProjectSyncAction) {
          val toolbar = content.editorToolbar
          val install = {
            toolbar.findViewById<View>(action.itemId)?.displayTooltipOnLongPress(this, TooltipTag.MAIN_SYNC)
          }
          if (toolbar.findViewById<View>(action.itemId) != null) {
            install()
          } else {
            toolbar.post { install() }
          }
        }
      }
    }
    menu.findItem(com.tom.rv2ide.R.id.action_project_tabs)?.isChecked =
      content.projectTabsScroll.visibility == android.view.View.VISIBLE
    content.editorToolbar.updateMenuDisplay()
  }

  /**
   * 02 Quick Build：给工具栏上的闪电按钮挂长按监听。
   *
   * <p>ACS 的工具栏是 MaterialToolbar + 原生 Menu（ActionMenuItemView），其 view id 就是
   * menu item id（见 ActionMenuItemView.initialize），所以直接按 id 找到按钮 view 设长按即可。
   * 按钮在溢出菜单里时 findViewById 返回 null，无需处理（溢出菜单长按由系统处理）。
   */
  private fun hookQuickBuildLongPress(itemId: Int) {
    val toolbar = content.editorToolbar
    val install = {
      val view = toolbar.findViewById<View>(itemId)
      if (view != null) {
        view.setOnLongClickListener {
          showQuickBuildDropdownMenu(view)
          true
        }
      }
    }
    if (toolbar.findViewById<View>(itemId) != null) {
      install()
    } else {
      toolbar.post { install() }
    }
  }

  /**
   * 02 Quick Build：长按闪电按钮打开的下拉菜单。
   *
   * <p>「Quick Build」走 ActionsRegistry 与工具栏点击同一条路径；「Restart session」重建并重装
   * proxy app（与工具栏按钮、对话框共用标准构建占位门控）；「Help」打开离线帮助页。
   */
  private fun showQuickBuildDropdownMenu(anchor: View) {
    val popup = PopupMenu(this, anchor)
    popup.menuInflater.inflate(com.tom.rv2ide.R.menu.menu_quick_build, popup.menu)
    val registry = getInstance() as? DefaultActionsRegistry
    val quickBuild = registry?.findAction(EDITOR_TOOLBAR, QuickBuildAction.ID)
    // 菜单项呈现与按钮完全相同的状态：prepare() 已决定能否启动、按钮当前做什么，
    // 无视它的菜单项会在按钮显示停止图标时仍提供「Quick Build」。
    popup.menu.findItem(com.tom.rv2ide.R.id.action_quick_build)?.apply {
      isVisible = quickBuild != null
      isEnabled = quickBuild?.enabled == true
      quickBuild?.let { title = it.label }
    }
    // 与按钮同一道门：标准 Gradle 构建占着槽位时重启会拆掉热会话，随后的重配置又被
    // SlotBusy 拒绝。
    popup.menu.findItem(com.tom.rv2ide.R.id.action_quick_build_restart_session)?.isEnabled =
      !QuickBuildAction.isBlockedByStandardBuild()
    popup.setOnMenuItemClickListener { item ->
      when (item.itemId) {
        com.tom.rv2ide.R.id.action_quick_build -> {
          if (quickBuild != null && quickBuild.enabled) {
            registry?.executeAction(quickBuild, createToolbarActionData())
          }
          true
        }

        com.tom.rv2ide.R.id.action_quick_build_restart_session -> {
          if (QuickBuildAction.isBlockedByStandardBuild()) {
            flashInfo(com.tom.rv2ide.resources.R.string.quick_build_standard_build_in_progress)
          } else {
            quickBuildSessionManager()?.restartSessionAndReprovision()
          }
          true
        }

        com.tom.rv2ide.R.id.action_quick_build_help -> {
          startActivity(Intent(this, com.tom.rv2ide.activities.HelpActivity::class.java))
          true
        }

        else -> {
          false
        }
      }
    }
    popup.show()
  }

  private fun createToolbarActionData(): ActionData {
    val data = ActionData()
    val currentEditor = getCurrentEditor()

    data.put(Context::class.java, this)
    data.put(CodeEditorView::class.java, currentEditor)

    if (currentEditor != null) {
      data.put(IDEEditor::class.java, currentEditor.editor)
      data.put(File::class.java, currentEditor.file)
    }
    return data
  }

  override fun getCurrentEditor(): CodeEditorView? =
    if (editorViewModel.getCurrentFileIndex() != -1) {
      getEditorAtIndex(editorViewModel.getCurrentFileIndex())
    } else {
      null
    }

  override fun getEditorAtIndex(index: Int): CodeEditorView? = _binding?.content?.editorContainer?.getChildAt(index) as? CodeEditorView

  override fun openFileAndSelect(
    file: File,
    selection: Range?,
  ) {
    openFile(file, selection)

    getEditorForFile(file)?.editor?.also { editor ->
      editor.postInLifecycle {
        if (selection == null) {
          editor.setSelection(0, 0)
          return@postInLifecycle
        }

        editor.validateRange(selection)
        editor.setSelection(selection)
      }
    }
  }

  override fun openFile(
    file: File,
    selection: Range?,
  ): CodeEditorView? {
    val range = selection ?: Range.NONE
    if (file.isFile) {
      val delegated =
        runCatching { PluginHostRuntime.getManager()?.delegateFileOpen(file) == true }
          .onFailure { log.warn("Plugin file open delegation failed for {}", file, it) }
          .getOrDefault(false)
      if (delegated) {
        log.info("File open delegated to plugin: {}", file)
        return null
      }
    }
    if (ImageUtils.isImage(file)) {
      openImage(this, file)
      return null
    }

    val index = openFileAndGetIndex(file, range)
    val tab = content.tabs.getTabAt(index)
    if (tab != null && index >= 0 && !tab.isSelected) {
      tab.select()
    }

    editorViewModel.startDrawerOpened = false
    editorViewModel.displayedFileIndex = index

    return try {
      getEditorAtIndex(index)
    } catch (th: Throwable) {
      log.error("Unable to get editor fragment at opened file index {}", index, th)
      null
    }
  }

  override fun openFileAndGetIndex(
    file: File,
    selection: Range?,
  ): Int {
    val openedFileIndex = findIndexOfEditorByFile(file)
    if (openedFileIndex != -1) {
      return openedFileIndex
    }

    if (!file.exists()) {
      return -1
    }

    val position = editorViewModel.getOpenedFileCount()

    log.info("Opening file at index {} file:{}", position, file)

    val editor = CodeEditorView(this, file, selection!!)
    editor.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)

    content.editorContainer.addView(editor)
    content.tabs.addTab(content.tabs.newTab())

    editorViewModel.addFile(file)
    editorViewModel.setCurrentFile(position, file)

    updateTabs()

    onFileLoaded(editor, file)

    return position
  }

  override fun getEditorForFile(file: File): CodeEditorView? {
    for (i in 0 until editorViewModel.getOpenedFileCount()) {
      val editor = content.editorContainer.getChildAt(i) as? CodeEditorView
      if (file == editor?.file) return editor
    }
    return null
  }

  override fun findIndexOfEditorByFile(file: File?): Int {
    if (file == null) {
      log.error("Cannot find index of a null file.")
      return -1
    }

    for (i in 0 until editorViewModel.getOpenedFileCount()) {
      val opened: File = editorViewModel.getOpenedFile(i)
      // 插件标签页也占着文件槽位，但只有真正的代码编辑器才能被当作“已打开文件”复用。
      if (opened == file && getEditorAtIndex(i) != null) {
        return i
      }
    }

    return -1
  }

  /**
   * Implementation of abstract doSaveFile method from BaseEditorActivity Uses the existing save
   * functionality in EditorHandlerActivity
   */
  override fun doSaveFile(editor: CodeEditorView): Boolean {
    return try {
      val index = findIndexOfEditorByFile(editor.file)
      if (index < 0) {
        return false
      }

      if (!editor.isModified) {
        return true
      }

      // Use runBlocking since this method isn't suspend but editor.save() is
      kotlinx.coroutines.runBlocking {
        val result = editor.save()

        if (result) {
          runOnUiThread {
            val tab = content.tabs.getTabAt(index)
            if (tab?.text?.startsWith('*') == true) {
              tab.text = tab.text!!.substring(startIndex = 1)
            }
            editorViewModel.areFilesModified = hasUnsavedFiles()
          }
        }

        result
      }
    } catch (e: Exception) {
      log.error("Error saving file: ${editor.file?.absolutePath}", e)
      false
    }
  }

  override fun saveAllAsync(
    notify: Boolean,
    requestSync: Boolean,
    processResources: Boolean,
    progressConsumer: ((Int, Int) -> Unit)?,
    runAfter: (() -> Unit)?,
  ) {
    editorActivityScope.launch {
      saveAll(notify, requestSync, processResources, progressConsumer)
      runAfter?.invoke()
    }
  }

  override suspend fun saveAll(
    notify: Boolean,
    requestSync: Boolean,
    processResources: Boolean,
    progressConsumer: ((Int, Int) -> Unit)?,
  ): Boolean {
    val result = saveAllResult(progressConsumer)

    // don't bother to switch the context if we don't need to
    if (notify || (result.gradleSaved && requestSync)) {
      withContext(Dispatchers.Main) {
        if (notify) {
          flashSuccess(string.all_saved)
        }

        if (result.gradleSaved && requestSync) {
          editorViewModel.isSyncNeeded = true
        }
      }
    }

    if (processResources) {
      // 02 Quick Build：资源保存后的 generateSources 走延后器（无会话立即执行，活跃会话合并延后）。
      com.tom.rv2ide.quickbuild.GenerateSourcesDeferral
        .notifyResourceSaved()
    }

    return result.gradleSaved
  }

  override suspend fun saveAllResult(progressConsumer: ((Int, Int) -> Unit)?): SaveResult {
    return performFileSave {
      val result = SaveResult()
      for (i in 0 until editorViewModel.getOpenedFileCount()) {
        saveResultInternal(i, result)
        progressConsumer?.invoke(i + 1, editorViewModel.getOpenedFileCount())
      }

      return@performFileSave result
    }
  }

  override suspend fun saveResult(
    index: Int,
    result: SaveResult,
  ) {
    performFileSave { saveResultInternal(index, result) }
  }

  private suspend fun saveResultInternal(
    index: Int,
    result: SaveResult,
  ): Boolean {
    if (index < 0 || index >= editorViewModel.getOpenedFileCount()) {
      return false
    }

    val frag = getEditorAtIndex(index) ?: return false
    val fileName = frag.file?.name ?: return false

    run {
      // Must be called before frag.save()
      // Otherwise, it'll always return false
      val modified = frag.isModified
      if (!frag.save()) {
        return false
      }

      val isGradle = fileName.endsWith(".gradle") || fileName.endsWith(".gradle.kts")
      val isXml: Boolean = fileName.endsWith(".xml")
      if (!result.gradleSaved) {
        result.gradleSaved = modified && isGradle
      }

      if (!result.xmlSaved) {
        result.xmlSaved = modified && isXml
      }
    }

    val hasUnsaved = hasUnsavedFiles()

    withContext(Dispatchers.Main) {
      editorViewModel.areFilesModified = hasUnsaved

      // set tab as unmodified
      val tab = content.tabs.getTabAt(index) ?: return@withContext
      if (tab.text!!.startsWith('*')) {
        tab.text = tab.text!!.substring(startIndex = 1)
      }
    }

    return true
  }

  private fun hasUnsavedFiles() = editorViewModel.getOpenedFiles().any { file -> getEditorForFile(file)?.isModified == true }

  private suspend inline fun <T : Any?> performFileSave(crossinline action: suspend () -> T): T {
    setFilesSaving(true)
    try {
      return action()
    } finally {
      setFilesSaving(false)
    }
  }

  private suspend fun setFilesSaving(saving: Boolean) {
    withContext(Dispatchers.Main.immediate) { editorViewModel.areFilesSaving = saving }
  }

  override fun areFilesModified(): Boolean = editorViewModel.areFilesModified

  override fun areFilesSaving(): Boolean = editorViewModel.areFilesSaving

  override fun closeFile(
    index: Int,
    runAfter: () -> Unit,
  ) {
    if (index < 0 || index >= editorViewModel.getOpenedFileCount()) {
      log.error("Invalid file index. Cannot close.")
      return
    }

    val opened = editorViewModel.getOpenedFile(index)
    log.info("Closing file: {}", opened)

    val editor = getEditorAtIndex(index)
    val pluginTab = getPluginTabAt(index)
    if (editor?.isModified == true) {
      log.info("File has been modified: {}", opened)
      notifyFilesUnsaved(listOf(editor)) { closeFile(index, runAfter) }
      return
    }

    if (editor != null) {
      editor.close()
    } else if (pluginTab != null) {
      detachPluginTab(pluginTab)
    } else {
      log.error("Cannot save file before close. Editor instance is null")
    }

    editorViewModel.removeFile(index)
    content.apply {
      tabs.removeTabAt(index)
      editorContainer.removeViewAt(index)
    }
    PluginHostRuntime.getManager()?.notifyFileClosed(opened)

    editorViewModel.areFilesModified = hasUnsavedFiles()

    updateTabs()
    runAfter()
  }

  override fun closeOthers() {
    if (editorViewModel.getOpenedFileCount() == 0) {
      return
    }

    val unsavedFiles =
      editorViewModel.getOpenedFiles().map(::getEditorForFile).filter {
        it != null && it.isModified
      }

    if (unsavedFiles.isNotEmpty()) {
      notifyFilesUnsaved(unsavedFiles) { closeOthers() }
      return
    }

    // 标签栏可能包含插件预览标签（没有 CodeEditorView）；按“当前标签位置”关闭其他标签，
    // 避免旧实现遇到 null 编辑器时死循环。
    while (editorViewModel.getOpenedFileCount() > 1) {
      val selected = content.tabs.selectedTabPosition
      val closeIndex =
        if (selected <= 0) {
          if (editorViewModel.getOpenedFileCount() > 1) 1 else break
        } else {
          0
        }
      closeFile(closeIndex)
    }
  }

  override fun closeAll(runAfter: () -> Unit) {
    val unsavedFiles =
      editorViewModel.getOpenedFiles().map(this::getEditorForFile).filter {
        it != null && it.isModified
      }

    if (unsavedFiles.isNotEmpty()) {
      // There are unsaved files
      notifyFilesUnsaved(unsavedFiles) { closeAll(runAfter) }
      return
    }

    // Files were already saved, close all files one by one
    val container = content.editorContainer
    for (i in 0 until container.childCount) {
      when (val child = container.getChildAt(i)) {
        is CodeEditorView -> child.close()
        is PluginTabContainer -> detachPluginTab(child)
        else -> log.error("Unable to close file at index {}", i)
      }
    }

    editorViewModel.removeAllFiles()
    content.apply {
      tabs.removeAllTabs()
      tabs.requestLayout()
      editorContainer.removeAllViews()
    }

    runAfter()
  }

  override fun getOpenedFiles() =
    editorViewModel.getOpenedFiles().mapIndexedNotNull { index, file ->
      val editor = getEditorAtIndex(index)?.editor ?: return@mapIndexedNotNull null
      OpenedFile(file.absolutePath, editor.cursorLSPRange)
    }

  private fun notifyFilesUnsaved(
    unsavedEditors: List<CodeEditorView?>,
    invokeAfter: Runnable,
  ) {
    if (isDestroying) {
      // Do not show unsaved files dialog if the activity is being destroyed
      // TODO Use a service to save files and to avoid file content loss
      for (editor in unsavedEditors) {
        editor?.markUnmodified()
      }
      invokeAfter.run()
      return
    }

    val mapped = unsavedEditors.mapNotNull { it?.file?.absolutePath }
    val builder =
      newYesNoDialog(
        context = this,
        title = getString(string.title_files_unsaved),
        message = getString(string.msg_files_unsaved, TextUtils.join("\n", mapped)),
        positiveClickListener = { dialog, _ ->
          dialog.dismiss()
          saveAllAsync(notify = true, runAfter = { runOnUiThread(invokeAfter) })
        },
      ) { dialog, _ ->
        dialog.dismiss()
        // Mark all the files as saved, then try to close them all
        for (editor in unsavedEditors) {
          editor?.markAsSaved()
        }
        invokeAfter.run()
      }
    builder.show()
  }

  @Subscribe(threadMode = ThreadMode.MAIN)
  fun onFileRenamed(event: FileRenameEvent) {
    val index = findIndexOfEditorByFile(event.file)
    if (index < 0 || index >= content.tabs.tabCount) {
      return
    }

    val editor = getEditorAtIndex(index) ?: return
    editorViewModel.updateFile(index, event.newFile)
    editor.updateFile(event.newFile)

    updateTabs()
  }

  @Subscribe(threadMode = ThreadMode.MAIN)
  fun onDocumentChange(event: DocumentChangeEvent) {
    val index = findIndexOfEditorByFile(event.file.toFile())
    // 内容变化事件异步投递，保存完成后到达的旧事件不能重新标记页签。
    if (index < 0 || getEditorAtIndex(index)?.isModified != true) return

    editorViewModel.areFilesModified = true
    val tab = content.tabs.getTabAt(index) ?: return
    if (tab.text?.startsWith('*') == true) {
      return
    }

    // mark as modified
    tab.text = "*${tab.text}"
  }

  /** 在编辑器里保存了键位文件时立即重载 keymap。 */
  @Subscribe(threadMode = ThreadMode.MAIN)
  fun onKeymapFileSaved(event: DocumentSaveEvent) {
    val userFile = KeymapHolder.store.userFile() ?: return
    if (event.savedFile == userFile.toPath()) {
      reloadKeymap(KeymapHolder.store)
    }
  }

  private fun updateTabs() {
    editorActivityScope.launch {
      val files = editorViewModel.getOpenedFiles()
      val dupliCount = mutableMapOf<String, Int>()
      val names = MutableIntObjectMap<Pair<String, Int>>()

      val nameBuilder = UniqueNameBuilder<File>("", File.separator)

      files.forEach {
        var count = dupliCount[it.name] ?: 0
        dupliCount[it.name] = ++count
        nameBuilder.addPath(it, it.path)
      }

      for (index in 0 until content.tabs.tabCount) {
        val file = files.getOrNull(index) ?: continue
        if (getPluginTabAt(index) != null) continue
        val count = dupliCount[file.name] ?: 0

        val isModified = getEditorAtIndex(index)?.isModified ?: false
        var name = if (count > 1) nameBuilder.getShortPath(file) else file.name
        if (isModified) {
          name = "*$name"
        }

        names[index] = name to FileExtension.Factory.forFile(file).icon
      }

      withContext(Dispatchers.Main) {
        names.forEach { index, (name, iconId) ->
          val tab = content.tabs.getTabAt(index) ?: return@forEach
          tab.icon = ResourcesCompat.getDrawable(resources, iconId, theme)
          tab.text = name
        }
      }
    }
  }

  /** 深链交接用的身份令牌：只用于身份比较，不把 Activity 引用存进进程级对象。 */
  private val handoffOwner = Any()

  /** 最近一次深链请求，用于丢弃被后到请求取代的慢解析结果。 */
  private var latestDeepLinkRequest: DeepLinkRequest? = null

  private fun currentProjectPathOrBlank(): String = runCatching { ProjectManagerImpl.getInstance().projectDirPath }.getOrDefault("")

  private fun sameProjectPath(
    a: String,
    b: String,
  ): Boolean {
    if (a == b) return true
    return runCatching { File(a).canonicalPath == File(b).canonicalPath }.getOrDefault(false)
  }

  /**
   * 深链 `onNewIntent` 路由（基类 [BaseEditorActivity.handleDeepLinkNewIntent] 钩子）。
   * 返回 false 表示该 intent 不带深链请求，交回基类按普通切项目处理。
   */
  override fun handleDeepLinkNewIntent(intent: Intent): Boolean {
    val request = intent.getDeepLinkRequest() ?: return false

    // 关闭项目确认框显示期间拒绝深链：不能一边等用户确认关闭、一边切换项目。
    if (isProjectCloseDialogShowing) {
      // Toast 而非 Flashbar：对话框窗口在最上层，Activity 内的 Flashbar 会被遮住。
      Toast.makeText(this, string.msg_project_close_in_progress, Toast.LENGTH_SHORT).show()
      return true
    }

    val currentPath = currentProjectPathOrBlank()
    // setIntent 会替换旧 intent，先保留旧 intent 上尚未应用的待应用文件请求。
    val previousIntentPending = this.intent?.getPendingFileRequest()
    val isProjectSwitchIntent =
      (
        !request.isCurrentProject &&
          !isDeepLinkTargetOfOpenProject(currentPath, request.projectName, projectsRoot())
      ) ||
        intent.getStringExtra(BaseEditorActivity.EXTRA_PROJECT_PATH)?.let { it != currentPath } == true
    if (!isProjectSwitchIntent && !intent.hasExtra(PendingFileRequest.EXTRA_KEY)) {
      previousIntentPending?.let { armPendingFileRequest(intent, it) }
    }
    setIntent(intent)

    // 消费记录必须持久化：进程死亡后系统会原样重投递该 intent 给 onCreate。
    consumedDeepLinkRequests.add(request)
    intent.removeExtra(DeepLinkRequest.EXTRA_KEY)
    latestDeepLinkRequest = request

    // 通配符不按名查找、不切换项目，只作用于当前打开的项目。
    if (request.isCurrentProject) {
      openInCurrentProject(request)
      return true
    }

    lifecycleScope.launch(Dispatchers.IO) {
      val lookup = resolveDeepLinkProject(projectsRoot(), request.projectName)
      withContext(Dispatchers.Main) {
        if (isFinishing || isDestroyed) return@withContext
        // 后到的请求已取代本次慢解析，丢弃旧结果。
        if (latestDeepLinkRequest !== request) return@withContext
        if (lookup is DeepLinkProjectLookup.Found) {
          switchToProject(lookup.projectDir.absolutePath, request.fileRequest)
        } else {
          when (lookup) {
            is DeepLinkProjectLookup.NotFound -> {
              DeepLinkMetrics.record(request, DeepLinkOutcome.PROJECT_NOT_FOUND)
            }

            is DeepLinkProjectLookup.Unverifiable -> {
              DeepLinkMetrics.record(request, DeepLinkOutcome.PROJECT_UNVERIFIABLE)
            }

            is DeepLinkProjectLookup.NoProjectOpen -> {
              DeepLinkMetrics.record(request, DeepLinkOutcome.NO_PROJECT_OPEN)
            }

            else -> {}
          }
        }
      }
    }
    return true
  }

  /** 通配符链接：在当前项目内打开文件；无项目/正在结束/视图已销毁时提示无项目。 */
  private fun openInCurrentProject(request: DeepLinkRequest) {
    val projectPath = currentProjectPathOrBlank()
    if (isFinishing || projectPath.isBlank() || _binding == null) {
      DeepLinkMetrics.record(request, DeepLinkOutcome.NO_PROJECT_OPEN)
      if (!isDestroyed) flashError(getString(string.msg_deeplink_no_project_open))
      return
    }
    navigateWithinOpenProject(request.fileRequest)
  }

  /**
   * 把深链目标项目切换为当前项目（ACS 多标签语义：已打开则切标签，未打开则新建会话，
   * 不关闭其它项目）。无法原地切换（finishing / 路径空 / 视图已销毁）时通过
   * [PendingDeepLinkOpen] 延迟到 onDestroy 之后交接。
   */
  private fun switchToProject(
    newProjectPath: String,
    fileRequest: PendingFileRequest?,
  ) {
    val currentProjectPath = currentProjectPathOrBlank()
    when {
      isFinishing -> {
        PendingDeepLinkOpen.arm(
          handoffOwner,
          DeepLinkOpenRequest(newProjectPath, fileRequest, previousProjectPath = currentProjectPath),
        )
      }

      currentProjectPath.isBlank() || _binding == null -> {
        PendingDeepLinkOpen.arm(
          handoffOwner,
          DeepLinkOpenRequest(newProjectPath, fileRequest, previousProjectPath = currentProjectPath),
        )
        finish()
      }

      sameProjectPath(newProjectPath, currentProjectPath) -> {
        navigateWithinOpenProject(fileRequest)
      }

      else -> {
        editorTabsViewModel.refresh()
        switchProjectTab(newProjectPath, pendingFileRequest = fileRequest)
      }
    }
  }

  /**
   * 在当前打开的项目中应用文件请求：项目已就绪直接打开；同步中则挂在 intent 上，
   * 等 `postProjectInit` 同步完成后再应用。
   */
  private fun navigateWithinOpenProject(fileRequest: PendingFileRequest?) {
    val workspace = runCatching { ProjectManagerImpl.getInstance().getWorkspace() }.getOrNull()
    val projectReady = workspace != null && !editorViewModel.isInitializing
    if (projectReady) {
      fileRequest?.let {
        applyDeepLinkFileRequest(it)
        // 本次请求取代了 intent 上可能遗留的旧请求。
        drainPendingFileRequest()
      }
    } else {
      fileRequest?.let { armPendingFileRequest(intent, it) }
    }
  }

  /** 供基类在 `switchProjectTab` 的“已在该项目”分支调用。 */
  internal fun applyDeepLinkFileRequestForCurrentProject(request: PendingFileRequest?) {
    navigateWithinOpenProject(request)
  }

  /**
   * 项目就绪（已同步且非初始化中）时取出并应用挂在 intent 上的深链文件请求。
   * 供恢复已同步项目文件后调用；未就绪时保持 armed，由 `postProjectInit` 处理。
   */
  internal fun applyPendingDeepLinkFileRequestIfAny() {
    val workspace = runCatching { ProjectManagerImpl.getInstance().getWorkspace() }.getOrNull()
    if (workspace == null || editorViewModel.isInitializing) return
    val request = drainPendingFileRequest() ?: return
    applyDeepLinkFileRequest(request)
  }

  /** 不检查同步状态，直接取出并应用挂起的深链文件请求（配置变更重建跳过 postProjectInit 时用）。 */
  internal fun applyPendingDeepLinkFileRequestNow() {
    val request = drainPendingFileRequest() ?: return
    applyDeepLinkFileRequest(request)
  }

  /**
   * 在当前打开的项目里解析并打开深链文件，定位到 1-based 行列对应的 0-based 位置。
   * 文件路径来自攻击者可控制的 URL，经 [resolveWithinDirectory] 做三层包含校验。
   */
  private fun applyDeepLinkFileRequest(request: PendingFileRequest) {
    // 主线程先读项目路径：IO 返回后若项目已切走，不能把旧项目的文件开进新项目。
    val projectDirPath = currentProjectPathOrBlank()
    if (projectDirPath.isBlank()) return
    lifecycleScope.launch(Dispatchers.IO) {
      val projectDir = File(projectDirPath)
      val file =
        try {
          resolveWithinDirectory(projectDir, request.filePath)?.takeIf { it.isFile }
        } catch (e: CancellationException) {
          throw e
        } catch (e: SecurityException) {
          log.error("Failed to resolve deep-link file request for {}", request.filePath, e)
          withContext(Dispatchers.Main) {
            if (!isFinishing && !isDestroyed) {
              flashError(getString(string.msg_deeplink_scan_failed))
            }
          }
          return@launch
        }

      withContext(Dispatchers.Main) {
        if (isFinishing || isDestroyed) return@withContext
        if (currentProjectPathOrBlank() != projectDirPath) return@withContext
        if (file == null) {
          flashError(
            if (request.viaWildcard) {
              getString(
                string.msg_deeplink_file_not_found_in_project,
                request.filePath,
                projectDir.name,
              )
            } else {
              getString(string.msg_deeplink_file_not_found, request.filePath)
            },
          )
          return@withContext
        }

        val (line, lineInvalidRaw) = zeroBasedOrInvalid(request.lineRaw)
        val (column, columnInvalidRaw) = zeroBasedOrInvalid(request.columnRaw)

        fun shown(raw: String) = raw.ifEmpty { getString(string.msg_deeplink_no_value) }
        // 最多一条 Flashbar：非法行列同时出现时不叠两条。
        when {
          lineInvalidRaw != null -> {
            flashError(getString(string.msg_deeplink_invalid_line, shown(lineInvalidRaw)))
          }

          columnInvalidRaw != null -> {
            flashError(getString(string.msg_deeplink_invalid_column, shown(columnInvalidRaw)))
          }
        }

        openFileAndSelect(file, Range.pointRange(Position(line, column)))
        if (request.viaWildcard) hideBottomSheet()
      }
    }
  }

  /**
   * 1-based 深链行列转 0-based；原始段存在但非法（非正整数）时同时返回原始值用于提示，
   * 段缺失（null）不提示。
   */
  private fun zeroBasedOrInvalid(raw: String?): Pair<Int, String?> {
    raw ?: return 0 to null
    val parsed = raw.toIntOrNull()
    return if (parsed == null || parsed <= 0) 0 to raw else (parsed - 1) to null
  }

  override fun postProjectInit(
    isSuccessful: Boolean,
    failure: TaskExecutionResult.Failure?,
  ) {
    super.postProjectInit(isSuccessful, failure)
    // 成功与失败都 drain：失败时不清掉会遗留到下一次成功同步时误触发。
    val request = drainPendingFileRequest() ?: return
    if (!isSuccessful) return
    applyDeepLinkFileRequest(request)
  }

  private fun drainPendingDeepLinkOpen() {
    val pending = PendingDeepLinkOpen.drainArmedBy(handoffOwner) ?: return
    performPendingDeepLinkOpen(pending)
  }

  /** 在旧实例真正销毁后启动新编辑器实例打开交接目标项目与文件。 */
  private fun performPendingDeepLinkOpen(pending: DeepLinkOpenRequest) {
    val ctx = applicationContext
    val previousProjectPath = pending.previousProjectPath ?: currentProjectPathOrBlank()
    if (!pending.bookkeepingAlreadyRecorded) {
      WizardPreferences.addRecentProject(ctx, pending.projectRoot)
    }
    ctx.startActivity(
      Intent(ctx, EditorActivityKt::class.java).apply {
        putExtra(BaseEditorActivity.EXTRA_PROJECT_PATH, pending.projectRoot)
        if (previousProjectPath.isNotBlank()) {
          putExtra(DeepLinkRequest.EXTRA_PREVIOUS_PROJECT_PATH, previousProjectPath)
        }
        pending.fileRequest?.let { putExtra(PendingFileRequest.EXTRA_KEY, it) }
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      },
    )
  }

  override fun onDestroy() {
    super.onDestroy()
    com.tom.rv2ide.managers.CodeCompletionManager
      .clearInstance()
    // 必须在 super.onDestroy() 之后 drain：旧实例已确认销毁，新 Intent 才不会被重投递给垂死实例。
    drainPendingDeepLinkOpen()
  }

  /** 编辑器标签栏里承载插件 Fragment 的容器；与代码编辑器标签共用同一槽位索引。 */
  private class PluginTabContainer(
    context: Context,
  ) : FrameLayout(context) {
    var pluginId: String = ""
    var stableKey: String = ""
    var fragmentClassName: String = ""
    var fragmentTag: String = ""
    var associatedFile: File? = null
  }
}
