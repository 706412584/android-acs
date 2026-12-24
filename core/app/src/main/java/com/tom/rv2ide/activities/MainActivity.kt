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

package com.tom.rv2ide.activities

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.transition.TransitionManager
import androidx.transition.doOnEnd
import com.google.android.material.transition.MaterialSharedAxis
import com.tom.rv2ide.BuildConfig
import com.tom.rv2ide.R
import com.tom.rv2ide.actions.ActionData
import com.tom.rv2ide.actions.commands.CommandContext
import com.tom.rv2ide.activities.editor.BaseEditorActivity
import com.tom.rv2ide.activities.editor.EditorActivityKt
import com.tom.rv2ide.app.EdgeToEdgeIDEActivity
import com.tom.rv2ide.commands.MainScreenController
import com.tom.rv2ide.databinding.ActivityMainBinding
import com.tom.rv2ide.deeplink.ConsumedRequests
import com.tom.rv2ide.deeplink.DeepLinkMetrics
import com.tom.rv2ide.deeplink.DeepLinkOutcome
import com.tom.rv2ide.deeplink.DeepLinkProjectLookup
import com.tom.rv2ide.deeplink.DeepLinkRequest
import com.tom.rv2ide.deeplink.PendingFileRequest
import com.tom.rv2ide.deeplink.getDeepLinkRequest
import com.tom.rv2ide.deeplink.getParcelableArrayListCompat
import com.tom.rv2ide.deeplink.projectsRoot
import com.tom.rv2ide.deeplink.resolveDeepLinkProject
import com.tom.rv2ide.idetooltips.TooltipTag
import com.tom.rv2ide.idetooltips.displayTooltipOnLongPress
import com.tom.rv2ide.preferences.internal.GeneralPreferences
import com.tom.rv2ide.projects.IProjectManager
import com.tom.rv2ide.projects.internal.ProjectManagerImpl
import com.tom.rv2ide.resources.R.string
import com.tom.rv2ide.setup.updater.lsp.KotlinLspUpdater
import com.tom.rv2ide.setup.updater.lsp.data.LSPProperties
import com.tom.rv2ide.shortcuts.KeyDispatchRequest
import com.tom.rv2ide.shortcuts.KeymapHolder
import com.tom.rv2ide.shortcuts.ShortcutContext
import com.tom.rv2ide.shortcuts.hasVisibleModal
import com.tom.rv2ide.shortcuts.reloadKeymap
import com.tom.rv2ide.templates.ITemplateProvider
import com.tom.rv2ide.templates.preferences.WizardPreferences
import com.tom.rv2ide.ui.themes.IDETheme
import com.tom.rv2ide.ui.themes.IThemeManager
import com.tom.rv2ide.utils.DialogUtils
import com.tom.rv2ide.utils.flashError
import com.tom.rv2ide.utils.flashInfo
import com.tom.rv2ide.viewmodel.MainViewModel
import com.tom.rv2ide.viewmodel.MainViewModel.Companion.SCREEN_AI
import com.tom.rv2ide.viewmodel.MainViewModel.Companion.SCREEN_MAIN
import com.tom.rv2ide.viewmodel.MainViewModel.Companion.SCREEN_TEMPLATE_DETAILS
import com.tom.rv2ide.viewmodel.MainViewModel.Companion.SCREEN_TEMPLATE_LIST
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : EdgeToEdgeIDEActivity() {
  private lateinit var tomIDEUpdater: TomIDEUpdater
  private val viewModel by viewModels<MainViewModel>()
  private var defaultSoftInputMode = 0

  @Suppress("ktlint:standard:backing-property-naming")
  private var _binding: ActivityMainBinding? = null

  /** 已处理的深链请求（抗进程死亡重投递），随 onSaveInstanceState 持久化。 */
  private val consumedDeepLinkRequests = ConsumedRequests<DeepLinkRequest>()

  /** 已记录为 consumed 但项目未解析成功的请求，允许回传时重试。 */
  private val unresolvedDeepLinkRequests = ConsumedRequests<DeepLinkRequest>()

  /** 最近一次深链请求，用于丢弃被后到请求取代的慢解析结果。 */
  private var latestDeepLinkRequest: DeepLinkRequest? = null

  private var activeOpenPermissionDialog: AlertDialog? = null
  private var activeOpenPermissionDialogRequest: DeepLinkRequest? = null
  private var activeOpenPermissionDialogIsDeepLink = false

  private val onBackPressedCallback =
    object : OnBackPressedCallback(true) {
      override fun handleOnBackPressed() {
        if (viewModel.currentScreen.value == SCREEN_AI &&
          (
            supportFragmentManager.findFragmentById(R.id.assistant_page) as?
              com.tom.rv2ide.fragments.AssistantPageFragment
          )?.dismissConversationPanel() == true
        ) {
          return
        }
        viewModel.apply {
          if (creatingProject.value == true) {
            return@apply
          }

          val newScreen =
            when (currentScreen.value) {
              SCREEN_TEMPLATE_DETAILS -> SCREEN_TEMPLATE_LIST

              SCREEN_TEMPLATE_LIST -> SCREEN_MAIN

              // AI 助手页与模板向导是并列分支：返回键直接回主页，不回模板列表。
              SCREEN_AI -> SCREEN_MAIN

              else -> SCREEN_MAIN
            }

          if (currentScreen.value != newScreen) {
            // back = true：只有返回键能确定这是后退，转场方向据此判定。
            setScreen(newScreen, back = true)
          }
        }
      }
    }

  private val binding: ActivityMainBinding
    get() = checkNotNull(_binding)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // Android 10 缓存窗口创建时的模式；UNSPECIFIED 会在页面显隐后重算成 pan。
    defaultSoftInputMode =
      window.attributes.softInputMode.let { mode ->
        if ((mode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST) ==
          WindowManager.LayoutParams.SOFT_INPUT_ADJUST_UNSPECIFIED
        ) {
          mode or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        } else {
          mode
        }
      }
    window.setSoftInputMode(defaultSoftInputMode)
    tomIDEUpdater = TomIDEUpdater(this)
    // 主页已有小栈入口，悬浮窗在页面可见时让位，避免遮住工具和最近项目。
    com.tom.rv2ide.services.AssistantOverlayService
      .suppressWhileStarted(this, "main-workspace")
    binding.homeSettings.setOnClickListener {
      startActivity(Intent(this, PreferencesActivity::class.java))
    }
    // 文档入口从主页内容区移到顶栏（主页卡片仪表盘改版）。
    binding.homeDocs.setOnClickListener {
      com.tom.rv2ide.app.BaseApplication
        .getBaseInstance()
        .openDocs()
    }
    binding.homeDocs.displayTooltipOnLongPress(this, TooltipTag.HELP_HOME)
    // 启动时序：先让更新检查跑完，再打开上次项目。
    //
    // 反过来的话（先 openLastProject）会立刻 startActivity(EditorActivity)，
    // 而更新检查是异步网络请求——弹窗回来时 MainActivity 已被覆盖，弹窗挂在
    // 不可见的 Activity 上，用户永远看不到「有新版本」（实测 r13→1035 静默无提示）。
    //
    // 有更新时由弹窗按钮驱动后续：点「下载」直接进下载，点「跳过」/「浏览器」
    // 或直接关闭则继续打开上次项目。检查失败或无更新时立即继续，不拖慢启动。
    consumedDeepLinkRequests.restore(savedInstanceState?.getParcelableArrayListCompat<DeepLinkRequest>(KEY_CONSUMED_DEEP_LINK_REQUESTS))
    unresolvedDeepLinkRequests.restore(savedInstanceState?.getParcelableArrayListCompat<DeepLinkRequest>(KEY_UNRESOLVED_DEEP_LINK_REQUESTS))
    val launchDeepLink =
      intent?.getDeepLinkRequest()?.takeUnless { it in consumedDeepLinkRequests }
    if (launchDeepLink != null) {
      // 深链是显式导航：阻止更新检查的延迟回调抢开上次项目。
      viewModel.hasExplicitProjectNavigation = true
    }
    tomIDEUpdater.checkForUpdates(onNoUpdate = {
      // 显式导航后不能再让更新检查的延迟回调抢开旧项目。
      if (!viewModel.hasExplicitProjectNavigation) openLastProject()
    })
    if (launchDeepLink != null) {
      handleDeepLinkRequest(launchDeepLink)
    }

    viewModel.pendingProjectOpen.observe(this) { root ->
      if (root != null) {
        viewModel.pendingProjectOpen.value = null
        WizardPreferences.addRecentProject(this, root.absolutePath)
        openProject(root)
      }
    }

    viewModel.currentScreen.observe(this) { screen ->
      if (screen == -1) {
        return@observe
      }

      onScreenChanged(screen)
      onBackPressedCallback.isEnabled = screen != SCREEN_MAIN
    }

    if (viewModel.currentScreen.value == -1 && viewModel.previousScreen == -1) {
      viewModel.setScreen(SCREEN_MAIN)
    } else {
      onScreenChanged(viewModel.currentScreen.value)
    }

    onBackPressedDispatcher.addCallback(this, onBackPressedCallback)
    // KotlinLspUpdater 的清单也在 GitHub raw（国内不可达），CN 版跳过检查
    // （与 TomIDEUpdater 同理；它在 lsp-setup 模块读不到 core/app 的 BuildConfig，
    // 因此在调用点判断）。
    if (!BuildConfig.CN_MIRROR) {
      val updater = KotlinLspUpdater(this)
      updater.checkForUpdates(LSPProperties.kotlinLspVersion)
    }

    reloadKeymap(KeymapHolder.store)
  }

  override fun dispatchKeyEvent(event: KeyEvent): Boolean {
    val handled =
      KeymapHolder.dispatcher.dispatch(
        event,
        KeyDispatchRequest(
          screen = ShortcutContext.MAIN,
          hasModal = hasVisibleModal(),
          focusIsTextInput = currentFocus is EditText,
        ),
      ) {
        CommandContext(
          ActionData().apply { put(Context::class.java, this@MainActivity) },
          listOfNotNull(mainScreenControllerOrNull()),
        )
      }
    // 未命中任何命令时透传，不吞键。
    return handled || super.dispatchKeyEvent(event)
  }

  /** 主屏可见时提供 [MainScreenController] 能力；其他页面不暴露，避免命令误触发。 */
  private fun mainScreenControllerOrNull(): MainScreenController? {
    val fragment =
      supportFragmentManager.findFragmentById(R.id.main) as? com.tom.rv2ide.fragments.MainFragment
    if (fragment == null || !fragment.isAdded || !fragment.isVisible) return null
    return object : MainScreenController {
      override fun createProject() = fragment.createProjectFromCommand()

      override fun openProject() = fragment.openProjectFromCommand()

      override fun cloneRepository() = fragment.cloneRepositoryFromCommand()

      override fun openTerminal() = fragment.openTerminalFromCommand()

      override fun openPreferences() = fragment.openPreferencesFromCommand()
    }
  }

  override fun onResume() {
    super.onResume()
    // 临时让位由各页面/弹层配对管理，回前台不覆盖此前的展开状态。
    com.tom.rv2ide.services.AssistantOverlayService
      .restoreIfEnabled(this)
    if (viewModel.currentScreen.value == SCREEN_MAIN) bindHomeGreeting()
    reloadKeymap(KeymapHolder.store)
  }

  /** 主页顶栏问候语按当前时段显示；回到前台时也刷新，避免跨时段后还停在旧问候。 */
  private fun bindHomeGreeting() {
    val hour =
      java.util.Calendar
        .getInstance()
        .get(java.util.Calendar.HOUR_OF_DAY)
    val greeting =
      getString(
        when (hour) {
          in 5..10 -> R.string.acs_ui_home_greeting_morning
          in 11..12 -> R.string.acs_ui_home_greeting_noon
          in 13..17 -> R.string.acs_ui_home_greeting_afternoon
          in 18..22 -> R.string.acs_ui_home_greeting_evening
          else -> R.string.acs_ui_home_greeting_night
        },
      )
    val experimentsOn = com.tom.rv2ide.utils.Experiments.enabled
    binding.homePageTitle.text = if (experimentsOn) "$greeting." else greeting
    binding.homePageTitle.setOnClickListener(if (experimentsOn) { _ -> showExperiments() } else null)
  }

  /** 实验开关开启时点标题显示实验清单（07b 阶段 2）。 */
  private fun showExperiments() {
    val entries = com.tom.rv2ide.utils.Experiment.entries
    val items =
      if (entries.isEmpty()) {
        arrayOf("No experiments enabled")
      } else {
        entries.map { "${it.label} (${it.tracking})" }.toTypedArray()
      }
    androidx.appcompat.app.AlertDialog
      .Builder(this)
      .setTitle(R.string.app_name)
      .setItems(items, null)
      .setPositiveButton(android.R.string.ok, null)
      .show()
  }

  override fun onApplyWindowInsets(insets: androidx.core.view.WindowInsetsCompat) {
    super.onApplyWindowInsets(insets)
    systemBarInsets?.let(::onApplySystemBarInsets)
  }

  override fun onApplySystemBarInsets(insets: Insets) {
    systemBarInsets = insets
    val assistantVisible = viewModel.currentScreen.value == SCREEN_AI
    _binding?.fragmentContainersParent?.setPadding(
      if (assistantVisible) 0 else insets.left,
      0,
      if (assistantVisible) 0 else insets.right,
      if (assistantVisible) 0 else insets.bottom,
    )
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (hasFocus) updateAssistantWindow()
  }

  private fun updateAssistantWindow() {
    val assistantVisible = viewModel.currentScreen.value == SCREEN_AI
    // adjustPan 只保证输入文本可见，会把同卡片的操作行留在键盘下面。
    val adjust =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
      } else {
        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
      }
    window.setSoftInputMode(
      if (assistantVisible) {
        (defaultSoftInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST.inv()) or adjust
      } else {
        defaultSoftInputMode
      },
    )
    WindowInsetsControllerCompat(window, window.decorView).apply {
      systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
      if (assistantVisible) {
        hide(WindowInsetsCompat.Type.navigationBars())
      } else {
        show(WindowInsetsCompat.Type.navigationBars())
      }
    }
    if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
      val flags = View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
      @Suppress("DEPRECATION")
      window.decorView.systemUiVisibility =
        if (assistantVisible) {
          window.decorView.systemUiVisibility or flags
        } else {
          window.decorView.systemUiVisibility and flags.inv()
        }
    }
  }

  private fun onScreenChanged(screen: Int?) {
    binding.appbar.isVisible = screen != SCREEN_AI
    binding.homeBrandHeader.isVisible = screen == SCREEN_MAIN
    if (screen == SCREEN_MAIN) bindHomeGreeting()
    // 主页按预览稿去掉顶栏分隔线，其他页面保留
    binding.appbarDivider.isVisible = screen != SCREEN_MAIN
    binding.appToolBar.title =
      if (screen == SCREEN_MAIN) {
        null
      } else {
        getString(R.string.app_name) + if (com.tom.rv2ide.utils.Experiments.enabled) "." else ""
      }
    systemBarInsets?.let(::onApplySystemBarInsets)
    val previous = viewModel.previousScreen
    if (previous != -1) {
      val setAxisToX =
        (previous == SCREEN_TEMPLATE_LIST || previous == SCREEN_TEMPLATE_DETAILS) &&
          (screen == SCREEN_TEMPLATE_LIST || screen == SCREEN_TEMPLATE_DETAILS)

      val axis =
        if (setAxisToX) {
          MaterialSharedAxis.X
        } else {
          MaterialSharedAxis.Y
        }

      // 方向判定：返回键触发的切换一律是后退；否则看编号是否增大。
      //
      // 旧判据 `(screen - previous) == 1` 在 AI 页（SCREEN_AI=3）上会失效：
      // 主页(0) → AI(3) 差 3，会被误判成后退而播反向动画。编号是否增大对
      // 「主页→模板列表→详情」仍成立，对「主页↔AI」也成立，且不依赖编号连续。
      val isForward = if (viewModel.navigatingBack) false else (screen ?: 0) > previous

      val transition = MaterialSharedAxis(axis, isForward)
      transition.doOnEnd {
        viewModel.isTransitionInProgress = false
        onBackPressedCallback.isEnabled = viewModel.currentScreen.value != SCREEN_MAIN
      }

      viewModel.isTransitionInProgress = true
      TransitionManager.beginDelayedTransition(binding.root, transition)
    }

    val currentFragment =
      when (screen) {
        SCREEN_MAIN -> {
          binding.main
        }

        SCREEN_TEMPLATE_LIST -> {
          com.tom.rv2ide.templates
            .AtcInterface()
            .create(this)
        }

        SCREEN_TEMPLATE_DETAILS -> {
          binding.templateDetails
        }

        SCREEN_AI -> {
          binding.assistantPage
        }

        else -> {
          throw IllegalArgumentException("Invalid screen id: '$screen'")
        }
      }

    for (
    fragment in
    arrayOf(
      binding.main,
      binding.templateList,
      binding.templateDetails,
      binding.assistantPage,
    )
    ) {
      fragment.isVisible = fragment == currentFragment
    }
    updateAssistantWindow()
  }

  override fun bindLayout(): View {
    val homeColors =
      if (IThemeManager.getInstance().getCurrentTheme() == IDETheme.SUNNY_GLOW) {
        R.style.acs_home_brand_colors
      } else {
        R.style.acs_home_theme_colors
      }
    theme.applyStyle(homeColors, true)
    _binding = ActivityMainBinding.inflate(layoutInflater)
    return binding.root
  }

  private fun openLastProject() {
    _binding?.root?.post {
      if (_binding != null && !isFinishing && !isDestroyed &&
        !viewModel.hasExplicitProjectNavigation
      ) {
        tryOpenLastProject()
      }
    }
  }

  private fun tryOpenLastProject() {
    if (!GeneralPreferences.autoOpenProjects) {
      return
    }

    val openedProject = GeneralPreferences.lastOpenedProject
    if (GeneralPreferences.NO_OPENED_PROJECT == openedProject) {
      return
    }

    if (TextUtils.isEmpty(openedProject)) {
      app
      flashInfo(string.msg_opened_project_does_not_exist)
      return
    }

    val project = File(openedProject)
    if (!project.exists()) {
      flashInfo(string.msg_opened_project_does_not_exist)
      return
    }

    if (GeneralPreferences.confirmProjectOpen) {
      askProjectOpenPermission(project)
      return
    }

    openProject(project)
  }

  private fun askProjectOpenPermission(
    root: File,
    pendingFileRequest: PendingFileRequest? = null,
    deepLinkRequest: DeepLinkRequest? = null,
  ) {
    val isDeepLink = deepLinkRequest != null
    // 深链是用户刚点击的显式动作，可覆盖已有对话框；反之普通“自动打开上次项目”不能顶掉深链对话框。
    if (!isDeepLink &&
      activeOpenPermissionDialogIsDeepLink &&
      activeOpenPermissionDialog?.isShowing == true
    ) {
      return
    }
    // 被取代的对话框也视为已回答：记录旧请求，避免重建后再次弹框。
    if (activeOpenPermissionDialog?.isShowing == true) {
      consumedDeepLinkRequests.add(activeOpenPermissionDialogRequest)
    }
    activeOpenPermissionDialog?.dismiss()
    activeOpenPermissionDialogRequest = deepLinkRequest
    activeOpenPermissionDialogIsDeepLink = isDeepLink

    val builder = DialogUtils.newMaterialDialogBuilder(this)
    builder.setTitle(string.title_confirm_open_project)
    builder.setMessage(getString(string.msg_confirm_open_project, root.absolutePath))
    builder.setCancelable(false)
    builder.setPositiveButton(string.yes) { _, _ ->
      consumedDeepLinkRequests.add(deepLinkRequest)
      if (deepLinkRequest != null) {
        WizardPreferences.addRecentProject(this, root.absolutePath)
      }
      openProject(root, pendingFileRequest)
    }
    builder.setNegativeButton(string.no) { _, _ ->
      // 拒绝也是对该请求的决定，记录后避免重建时再次弹出。
      consumedDeepLinkRequests.add(deepLinkRequest)
    }
    activeOpenPermissionDialog =
      com.tom.rv2ide.services.AssistantOverlayService
        .suppressWhileShown(builder.create(), this, "resume-project-confirm")
        .also { it.show() }
  }

  /**
   * 打开项目，或切回已经打开的项目标签。
   *
   * <p>多标签页下「打开项目」有两种语义：
   * - 项目已经在会话表里 → **只切换**，不能走 `openSession`（它会触发 LRU 淘汰，
   *   在上限已满时可能把别的项目关掉）；
   * - 项目未打开 → 新建会话，并把路径带给编辑器 Activity。
   *
   * <p>两种情况都带 `EXTRA_PROJECT_PATH` 并加 `SINGLE_TOP`：编辑器 Activity 已存在时走
   * `onNewIntent` 原地切换，避免叠出第二个编辑器实例。
   */
  internal fun openProject(
    root: File,
    pendingFileRequest: PendingFileRequest? = null,
  ) {
    viewModel.hasExplicitProjectNavigation = true
    val previousProjectPath = runCatching { IProjectManager.getInstance().projectDirPath }.getOrNull()
    val manager = ProjectManagerImpl.getInstance()
    if (manager.isSessionOpen(root)) {
      manager.switchTo(root)
    } else {
      manager.openSession(root)
    }

    val intent =
      Intent(this, EditorActivityKt::class.java).apply {
        putExtra(BaseEditorActivity.EXTRA_PROJECT_PATH, root.absolutePath)
        previousProjectPath?.let {
          putExtra(DeepLinkRequest.EXTRA_PREVIOUS_PROJECT_PATH, it)
        }
        pendingFileRequest?.let { putExtra(PendingFileRequest.EXTRA_KEY, it) }
        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
      }
    startActivity(intent)
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    val request = intent.getDeepLinkRequest() ?: return
    val reforwarded =
      intent.getBooleanExtra(DeepLinkRequest.EXTRA_REFORWARDED_DEEP_LINK, false)
    // 仅对回传应用 consumed 门禁：新点击即使值相等也要处理；解析失败过的请求允许重试。
    if (reforwarded &&
      request in consumedDeepLinkRequests &&
      request !in unresolvedDeepLinkRequests
    ) {
      return
    }
    handleDeepLinkRequest(request)
  }

  /** 把深链项目名解析为磁盘项目并打开；失败按确定性/非确定性分别记录。 */
  private fun handleDeepLinkRequest(request: DeepLinkRequest) {
    viewModel.hasExplicitProjectNavigation = true
    unresolvedDeepLinkRequests.remove(request)
    latestDeepLinkRequest = request
    lifecycleScope.launch {
      val lookup =
        withContext(Dispatchers.IO) {
          resolveDeepLinkProject(projectsRoot(), request.projectName)
        }
      if (isFinishing || isDestroyed) return@launch
      if (lookup !is DeepLinkProjectLookup.Found) {
        when (lookup) {
          is DeepLinkProjectLookup.NoProjectOpen -> {
            flashError(getString(string.msg_deeplink_no_project_open))
            DeepLinkMetrics.record(request, DeepLinkOutcome.NO_PROJECT_OPEN)
          }

          is DeepLinkProjectLookup.NotFound -> {
            DeepLinkMetrics.record(request, DeepLinkOutcome.PROJECT_NOT_FOUND)
          }

          is DeepLinkProjectLookup.Unverifiable -> {
            DeepLinkMetrics.record(request, DeepLinkOutcome.PROJECT_UNVERIFIABLE)
          }

          else -> {}
        }
        // 只有确定结果才记录 consumed；Unverifiable 不记录，允许重试。
        if (lookup !is DeepLinkProjectLookup.Unverifiable && latestDeepLinkRequest === request) {
          consumedDeepLinkRequests.add(request)
          unresolvedDeepLinkRequests.add(request)
        }
        return@launch
      }
      if (latestDeepLinkRequest !== request) return@launch
      handleOpenProject(lookup.projectDir, request.fileRequest, request)
    }
  }

  private fun handleOpenProject(
    root: File,
    pendingFileRequest: PendingFileRequest?,
    deepLinkRequest: DeepLinkRequest?,
  ) {
    if (GeneralPreferences.confirmProjectOpen) {
      askProjectOpenPermission(root, pendingFileRequest, deepLinkRequest)
      return
    }
    consumedDeepLinkRequests.add(deepLinkRequest)
    if (deepLinkRequest != null) {
      WizardPreferences.addRecentProject(this, root.absolutePath)
    }
    openProject(root, pendingFileRequest)
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putParcelableArrayList(KEY_CONSUMED_DEEP_LINK_REQUESTS, consumedDeepLinkRequests.toSavedList())
    outState.putParcelableArrayList(KEY_UNRESOLVED_DEEP_LINK_REQUESTS, unresolvedDeepLinkRequests.toSavedList())
  }

  override fun onDestroy() {
    activeOpenPermissionDialog?.dismiss()
    activeOpenPermissionDialog = null
    tomIDEUpdater.cancelDownload()
    ITemplateProvider.getInstance().release()
    super.onDestroy()
    _binding = null
  }

  private companion object {
    private const val KEY_CONSUMED_DEEP_LINK_REQUESTS = "consumedDeepLinkRequests"
    private const val KEY_UNRESOLVED_DEEP_LINK_REQUESTS = "unresolvedDeepLinkRequests"
  }
}
