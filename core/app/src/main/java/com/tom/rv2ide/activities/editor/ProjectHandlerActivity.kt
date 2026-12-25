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

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams
import android.view.WindowManager
import androidx.activity.viewModels
import androidx.annotation.GravityInt
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import com.blankj.utilcode.util.ThreadUtils
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.chip.Chip
import com.tom.rv2ide.R
import com.tom.rv2ide.R.string
import com.tom.rv2ide.databinding.LayoutSearchProjectBinding
import com.tom.rv2ide.flashbar.Flashbar
import com.tom.rv2ide.fragments.sheets.ProgressSheet
import com.tom.rv2ide.handlers.EditorBuildEventListener
import com.tom.rv2ide.handlers.LspHandler.connectClient
import com.tom.rv2ide.handlers.LspHandler.destroyLanguageServers
import com.tom.rv2ide.lookup.Lookup
import com.tom.rv2ide.lsp.IDELanguageClientImpl
import com.tom.rv2ide.lsp.api.ILanguageServerRegistry
import com.tom.rv2ide.lsp.java.utils.CancelChecker
import com.tom.rv2ide.preferences.internal.BuildPreferences
import com.tom.rv2ide.preferences.internal.GeneralPreferences
import com.tom.rv2ide.projects.GradleProject
import com.tom.rv2ide.projects.IProjectManager
import com.tom.rv2ide.projects.IWorkspace
import com.tom.rv2ide.projects.builder.BuildService
import com.tom.rv2ide.projects.internal.ProjectManagerImpl
import com.tom.rv2ide.quickbuild.GenerateSourcesDeferral
import com.tom.rv2ide.quickbuild.GradleQuickBuildProvisioner
import com.tom.rv2ide.quickbuild.QuickBuildFlash
import com.tom.rv2ide.quickbuild.QuickBuildFlashes
import com.tom.rv2ide.quickbuild.QuickBuildGate
import com.tom.rv2ide.quickbuild.QuickBuildGraphWarmUp
import com.tom.rv2ide.quickbuild.QuickBuildOutputNarrator
import com.tom.rv2ide.quickbuild.QuickBuildPrebuildStagger
import com.tom.rv2ide.quickbuild.QuickBuildStatusBarUpdate
import com.tom.rv2ide.quickbuild.QuickBuildStatusTracker
import com.tom.rv2ide.quickbuild.QuickBuildWontStayUpRestart
import com.tom.rv2ide.quickbuild.domain.session.QuickBuildNotice
import com.tom.rv2ide.quickbuild.domain.session.QuickBuildSessionState
import com.tom.rv2ide.quickbuild.domain.session.QuickBuildStatus
import com.tom.rv2ide.quickbuild.quickBuildStatusBarUpdate
import com.tom.rv2ide.quickbuild.resolve
import com.tom.rv2ide.quickbuild.service.session.QuickBuildSessionManager
import com.tom.rv2ide.services.builder.BuildOutputLocation
import com.tom.rv2ide.services.builder.GradleBuildService
import com.tom.rv2ide.services.builder.GradleBuildServiceConnnection
import com.tom.rv2ide.services.builder.OldBuildOutput
import com.tom.rv2ide.services.builder.gradleDistributionParams
import com.tom.rv2ide.plugins.host.PluginHostRuntime
import com.tom.rv2ide.plugins.host.PluginProjectSearchBridge
import com.tom.rv2ide.tasks.TaskExecutor
import com.tom.rv2ide.tasks.executeAsyncProvideError
import org.appdevforall.codeonthego.plugins.extensions.ProjectSearchRequest
import com.tom.rv2ide.tooling.api.messages.AndroidInitializationParams
import com.tom.rv2ide.tooling.api.messages.InitializeProjectParams
import com.tom.rv2ide.tooling.api.messages.result.InitializeResult
import com.tom.rv2ide.tooling.api.messages.result.TaskExecutionResult
import com.tom.rv2ide.tooling.api.messages.result.TaskExecutionResult.Failure.PROJECT_DIRECTORY_INACCESSIBLE
import com.tom.rv2ide.tooling.api.messages.result.TaskExecutionResult.Failure.PROJECT_NOT_DIRECTORY
import com.tom.rv2ide.tooling.api.messages.result.TaskExecutionResult.Failure.PROJECT_NOT_FOUND
import com.tom.rv2ide.tooling.api.models.BuildVariantInfo
import com.tom.rv2ide.tooling.api.models.mapToSelectedVariants
import com.tom.rv2ide.ui.WorkspaceViews
import com.tom.rv2ide.utils.DURATION_INDEFINITE
import com.tom.rv2ide.utils.DialogUtils.newMaterialDialogBuilder
import com.tom.rv2ide.utils.RecursiveFileSearcher
import com.tom.rv2ide.utils.flashError
import com.tom.rv2ide.utils.flashInfo
import com.tom.rv2ide.utils.flashSuccess
import com.tom.rv2ide.utils.flashbarBuilder
import com.tom.rv2ide.utils.resolveAttr
import com.tom.rv2ide.utils.showOnUiThread
import com.tom.rv2ide.utils.withIcon
import com.tom.rv2ide.viewmodel.BuildVariantsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.stream.Collectors

/** @author Akash Yadav
 * Modifications by
 * Mohammed-baqer-null @ https://github.com/Mohammed-baqer-null
 */
@Suppress("MemberVisibilityCanBePrivate")
abstract class ProjectHandlerActivity : BaseEditorActivity() {
  protected val buildVariantsViewModel by viewModels<BuildVariantsViewModel>()

  protected var mSearchingProgress: ProgressSheet? = null
  protected var mFindInProjectDialog: AlertDialog? = null
  private var searchGeneration = 0
  protected var syncNotificationFlashbar: Flashbar? = null
  private var buildOutputSyncBanner: Flashbar? = null
  private var buildOutputSyncOffered = false

  protected var isFromSavedInstance = false
  protected var shouldInitialize = false

  protected var initializingFuture: CompletableFuture<out InitializeResult?>? = null

  val findInProjectDialog: AlertDialog
    get() {
      if (mFindInProjectDialog == null) {
        createFindInProjectDialog()
      }
      return mFindInProjectDialog!!
    }

  protected val mBuildEventListener = EditorBuildEventListener()
  private val quickBuildStatusTracker = QuickBuildStatusTracker()

  /**
   * 02 Quick Build：决定哪些结果值得弹 flashbar 的判定器。放在 ViewModel 上，配置变更后
   * 失败历史仍在（见 [com.tom.rv2ide.viewmodel.EditorViewModel.quickBuildFlashes]）。
   */
  private val quickBuildFlashes get() = editorViewModel.quickBuildFlashes

  /**
   * 02 Quick Build：把打开工程后的预构建推迟过「同步 + LSP 初始化 + 索引」的争用尖峰
   * （见 [QuickBuildPrebuildStagger]）。挂在编辑器 Activity 的 scope 上，关闭项目即丢弃。
   */
  private val prebuildStagger = QuickBuildPrebuildStagger(editorActivityScope)

  private var ownsQuickBuildStatus = false
  private var quickBuildCollectorJob: kotlinx.coroutines.Job? = null
  private var quickBuildNarratorSink: ((String) -> Unit)? = null

  /**
   * 02 Quick Build：把 GradleBuildService 的「内部构建进行中」同步进 ViewModel，让进度条
   * 知道有构建在跑而 Run 按钮不把它当成用户自己的构建。
   */
  private val internalBuildObserver =
    Observer<Boolean> { inProgress -> editorViewModel.isInternalBuildInProgress = inProgress }

  private val buildServiceConnection = GradleBuildServiceConnnection()

  companion object {
    const val STATE_KEY_FROM_SAVED_INSTANACE = "ide.editor.isFromSavedInstance"
    const val STATE_KEY_SHOULD_INITIALIZE = "ide.editor.isInitializing"
    private const val BOTTOM_SHEET_HIDE_REASON_FIND_DIALOG = "find_in_project_dialog"
  }

  abstract fun doCloseAll(runAfter: () -> Unit)

  abstract fun saveOpenedFiles()

  override fun doDismissSearchProgress() {
    if (mSearchingProgress?.isShowing == true) {
      mSearchingProgress!!.dismiss()
    }
  }

  override fun doConfirmProjectClose() {
    confirmProjectClose()
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // 深链转发回 MainActivity 的实例已 finish：不启动服务/观察者，避免干扰存活编辑器。
    if (abortedOnCreateForDeepLink) {
      return
    }

    savedInstanceState?.let {
      this.shouldInitialize = it.getBoolean(STATE_KEY_SHOULD_INITIALIZE, true)
      this.isFromSavedInstance = it.getBoolean(STATE_KEY_FROM_SAVED_INSTANACE, false)
    }
      ?: run {
        this.shouldInitialize = true
        this.isFromSavedInstance = false
      }

    editorViewModel._isSyncNeeded.observe(this) { isSyncNeeded ->
      if (!isSyncNeeded) {
        // dismiss if already showing
        syncNotificationFlashbar?.dismiss()
        return@observe
      }

      if (syncNotificationFlashbar?.isShowing() == true) {
        // already shown
        return@observe
      }

      notifySyncNeeded()
    }

    startServices()
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.apply {
      putBoolean(STATE_KEY_SHOULD_INITIALIZE, !editorViewModel.isInitializing)
      putBoolean(STATE_KEY_FROM_SAVED_INSTANACE, true)
    }
  }

  override fun onResume() {
    super.onResume()
    // 回到前台时重试「构建产物重定向」的同步引导（上次被 buildService/初始化状态挡住时）。
    if (initializingFuture?.isDone == true) {
      reconcileBuildOutputSyncOffer(afterInit = false)
    }
    // 02 Quick Build：与构建服务同步一次构建状态——内部构建（proxy app 构建）不计入用户的
    // 构建（isBuildInProgress），避免恢复/回前台后 Run 按钮误显示成「取消构建」。
    val service = Lookup.getDefault().lookup(BuildService.KEY_BUILD_SERVICE)
    editorViewModel.isBuildInProgress = service?.isUserVisibleBuildInProgress == true
    editorViewModel.isInternalBuildInProgress =
      (service as? GradleBuildService)?.isInternalBuildInProgress == true
    // 02 Quick Build：回到 IDE 前台时告知会话——停靠在「等待安装确认/等待重试」的会话据此重试
    // （安装确认对话框只在 IDE 前台才能拉起）。
    if (QuickBuildGate.isEnabled()) {
      QuickBuildGraphWarmUp.INSTANCE.sessionManagerOrNull?.onHostForegrounded()
    }
  }

  override fun onPause() {
    super.onPause()
    if (isDestroying && !abortedOnCreateForDeepLink) {
      // 02 Quick Build：会话管理器是进程级单例，其 provisioner 每次构建都重新读
      // IProjectManager 的项目路径。关闭项目时不 teardown，正在进行的预构建/会话会继续
      // 对着下一个打开的项目跑（或把下一个项目的预构建堵成无操作）。
      quickBuildSessionManager()?.restartSession()
      // reset these values here
      // sometimes, when the IDE closed and reopened instantly, these values prevent initialization
      // of the project
      //
      // S2 是「单 Activity + 多会话」：所有项目标签都活在这一个编辑器 Activity 里，
      // Activity 结束就意味着整个编辑器关闭，因此这里必须关掉全部会话。
      // （关单个标签走的是 BaseEditorActivity.closeProjectTab → closeSession(path)。）
      ProjectManagerImpl.getInstance().destroy()

      editorViewModel.isInitializing = false
      editorViewModel.isBuildInProgress = false
      editorViewModel.isInternalBuildInProgress = false
    }
  }

  /**
   * 02 Quick Build：把系统的低内存信号转发给会话，让活跃会话的编译 daemon 在真正的内存
   * 压力下让出堆（见 [QuickBuildSessionManager.onTrimMemory]）；切到后台不回收。
   */
  override fun onTrimMemory(level: Int) {
    super.onTrimMemory(level)
    quickBuildSessionManager()?.onTrimMemory(level)
  }

  /**
   * 02 Quick Build：会话管理器，门控关闭或依赖图尚未预热时为 null。
   *
   * <p>protected：长按下拉菜单在 [EditorHandlerActivity] 里也用它。
   */
  protected fun quickBuildSessionManager(): QuickBuildSessionManager? = QuickBuildGraphWarmUp.INSTANCE.sessionManagerOrNull

  /**
   * 02 Quick Build：任何完成的外部 Gradle 构建（Standard Run / 同步 / 用户构建）都可能改写
   * 会话所依赖的 build/ 输出，让会话刷新基线（见 [QuickBuildSessionManager.onStandardRunCompleted]）。
   *
   * <p>资源保存延后的 `generateSources` 构建除外：它不重新生成会话编译所用的内容
   * （见 [GenerateSourcesDeferral.claimOwnFinishedBuild]），交回去只会让会话白做一次全量重编译。
   */
  fun onExternalGradleBuildFinished() {
    if (GenerateSourcesDeferral.finishedBuildWasOwn()) {
      return
    }
    quickBuildSessionManager()?.onStandardRunCompleted()
  }

  override fun preDestroy() {
    syncNotificationFlashbar?.dismiss()
    syncNotificationFlashbar = null

    if (isDestroying && !abortedOnCreateForDeepLink) {
      releaseServerListener()
      this.initializingFuture?.cancel(true)
      this.initializingFuture = null

      // 01 P1：编辑器整体关闭时向插件回报项目关闭（必须在 closeProject 清会话之前）。
      com.tom.rv2ide.plugins.host.PluginWorkspaceReporter
        .projectClosed()
      closeProject(false)
    }

    if (!abortedOnCreateForDeepLink && IDELanguageClientImpl.isInitialized()) {
      IDELanguageClientImpl.shutdown()
    }

    super.preDestroy()

    if (isDestroying && !abortedOnCreateForDeepLink) {
      // 单 Activity 承载全部标签：Activity 结束 = 编辑器关闭，语言服务器可以整体停掉。
      // （关单个标签不会走到这里，见 closeProjectTab。）
      try {
        stopLanguageServers()
      } catch (err: Exception) {
        log.error("Failed to stop editor services.")
      }

      try {
        unbindService(buildServiceConnection)
        buildServiceConnection.onConnected = {}
      } catch (err: Throwable) {
        log.error("Unable to unbind service")
      } finally {
        Lookup.getDefault().apply {
          (lookup(BuildService.KEY_BUILD_SERVICE) as? GradleBuildService?)?.setEventListener(null)

          unregister(BuildService.KEY_BUILD_SERVICE)
        }

        mBuildEventListener.release()
        editorViewModel.isBoundToBuildSerice = false
      }
    }
  }

  fun setStatus(status: CharSequence) {
    setStatus(status, Gravity.CENTER)
  }

  fun setStatus(
    status: CharSequence,
    @GravityInt gravity: Int,
  ) {
    doSetStatus(status, gravity)
  }

  fun appendBuildOutput(str: String) {
    content.bottomSheet.appendBuildOut(str)
  }

  fun notifySyncNeeded() {
    notifySyncNeeded(onConfirm = { initializeProject() }, message = null, dismissText = null)
  }

  private fun notifySyncNeeded(onConfirm: () -> Unit) {
    notifySyncNeeded(onConfirm = onConfirm, message = null, dismissText = null)
  }

  /**
   * 显示同步提示条。
   *
   * @return 成功显示返回 true；被 guard（无 buildService / 正在初始化 / 正在构建）挡住返回 false。
   */
  private fun notifySyncNeeded(
    onConfirm: () -> Unit,
    message: CharSequence? = null,
    dismissText: CharSequence? = null,
  ): Boolean {
    val buildService = Lookup.getDefault().lookup(BuildService.KEY_BUILD_SERVICE)
    if (buildService == null || editorViewModel.isInitializing || buildService.isBuildInProgress) {
      return false
    }

    this.syncNotificationFlashbar?.dismiss()

    this.syncNotificationFlashbar =
      flashbarBuilder(
        duration = DURATION_INDEFINITE,
        backgroundColor = resolveAttr(R.attr.colorSecondaryContainer),
        messageColor = resolveAttr(R.attr.colorOnSecondaryContainer),
      ).withIcon(
        R.drawable.ic_sync,
        colorFilter = resolveAttr(R.attr.colorOnSecondaryContainer),
      ).message((message ?: getString(string.msg_sync_needed)).toString())
        .positiveActionText(string.btn_sync)
        .positiveActionTapListener {
          onConfirm()
          it.dismiss()
        }.negativeActionText((dismissText ?: getString(string.btn_ignore_changes)).toString())
        .negativeActionTapListener(Flashbar::dismiss)
        .build()

    this.syncNotificationFlashbar?.showOnUiThread()
    return true
  }

  /** 当前项目路径：优先活跃会话，其次管理器记录的路径。 */
  private fun currentProjectDirOrNull(): File? {
    val manager = ProjectManagerImpl.getInstance()
    return manager.activeSession()?.projectDir
      ?: runCatching { manager.projectDirPath }
        .getOrNull()
        ?.takeIf { it.isNotBlank() }
        ?.let(::File)
  }

  /**
   * 核对是否需要提示用户同步，以便把构建产物迁移到应用私有存储（CoGo ADFA-4930）。
   *
   * @param afterInit 为 true 表示刚完成一次同步（此时提示条可无条件替换/清除）；
   *   为 false 表示 onResume 重试（保留用户手动同步提示条的状态）。
   */
  private fun reconcileBuildOutputSyncOffer(afterInit: Boolean) {
    editorActivityScope.launch {
      val projectDir = currentProjectDirOrNull() ?: return@launch

      // 多标签页下不能依赖活跃会话：按项目路径取它的 workspace（未打开时为 null）。
      val workspace =
        try {
          ProjectManagerImpl.getInstance().getWorkspaceFor(projectDir)
        } catch (e: Exception) {
          null
        }
      val privateOutput = BuildPreferences.isPrivateBuildOutput
      val modelRelocated =
        BuildOutputLocation.modelRelocated(noBackupFilesDir, projectDir, workspace)
      val pending =
        if (privateOutput) {
          BuildOutputLocation.syncPending(modelRelocated) &&
            withContext(Dispatchers.IO) {
              BuildOutputLocation.syncCanRelocate(BuildOutputLocation.treeFor(noBackupFilesDir, projectDir), projectDir)
            }
        } else {
          // 切到工程目录后，已重定向的 model 需要一次同步才能把产物迁回工程目录。
          modelRelocated == true
        }

      withContext(Dispatchers.Main) {
        if (!pending) {
          if (
            buildOutputSyncBanner != null &&
            buildOutputSyncBanner === syncNotificationFlashbar &&
            (afterInit || !editorViewModel.isSyncNeeded)
          ) {
            buildOutputSyncBanner?.dismiss()
          }
          buildOutputSyncBanner = null
          buildOutputSyncOffered = false
        } else if (!buildOutputSyncOffered) {
          val shown =
            notifySyncNeeded(
              onConfirm = ::syncForBuildOutput,
              message =
                getString(
                  if (privateOutput) {
                    string.msg_sync_build_output_relocate
                  } else {
                    string.msg_sync_build_output_restore
                  },
                ),
              dismissText = getString(string.btn_not_now),
            )
          if (shown) {
            buildOutputSyncOffered = true
            buildOutputSyncBanner = syncNotificationFlashbar
          } else {
            // 被 guard 挡住：下次 onResume 重试
            buildOutputSyncOffered = false
          }
        }
      }
    }
  }

  private fun syncForBuildOutput() {
    initializeProject()
  }

  /** 构建产物已重定向后，一次性移除工程目录中的旧 build 产物。 */
  private fun removeOldBuildOutput() {
    if (!BuildPreferences.isPrivateBuildOutput) return
    editorActivityScope.launch {
      val manager = ProjectManagerImpl.getInstance()
      val projectDir = currentProjectDirOrNull() ?: return@launch
      val workspace =
        try {
          manager.getWorkspaceFor(projectDir)
        } catch (e: Exception) {
          null
        } ?: return@launch

      if (
        BuildOutputLocation.modelRelocated(noBackupFilesDir, projectDir, workspace) != true
      ) {
        return@launch
      }

      val projects = listOf(workspace.getRootProject()) + workspace.getSubProjects()
      val removed =
        withContext(Dispatchers.IO) {
          OldBuildOutput.removeOnce(
            BuildOutputLocation.treeFor(noBackupFilesDir, projectDir),
            workspace.getRootProject().projectDir,
            projects.map { it.projectDir },
            projects.map { it.buildDir },
          )
        }
      if (removed > 0) {
        log.info("Removed {} old build output folder(s) from {}", removed, projectDir)
        withContext(Dispatchers.Main) {
          flashInfo(getString(string.msg_old_build_output_removed))
        }
      }
    }
  }

  fun startServices() {
    val service = Lookup.getDefault().lookup(BuildService.KEY_BUILD_SERVICE) as GradleBuildService?
    if (editorViewModel.isBoundToBuildSerice && service != null) {
      log.info("Reusing already started Gradle build service")
      onGradleBuildServiceConnected(service)
      return
    } else {
      log.info("Binding to Gradle build service...")
    }

    buildServiceConnection.onConnected = this::onGradleBuildServiceConnected

    if (
      bindService(
        Intent(this, GradleBuildService::class.java),
        buildServiceConnection,
        BIND_AUTO_CREATE or BIND_IMPORTANT,
      )
    ) {
      log.info("Bind request for Gradle build service was successful...")
    } else {
      log.error("Gradle build service doesn't exist or the IDE is not allowed to access it.")
    }

    initLspClient()
  }

  /**
   * Initialize (sync) the project.
   *
   * @param buildVariantsProvider A function which returns the map of project paths to the selected
   *   build variants. This function is called asynchronously.
   */
  fun initializeProject(buildVariantsProvider: () -> Map<String, String>) {
    // 不再用阻塞式 ProgressDialog 包住准备阶段：准备 build variants 是编辑器启动的一部分，
    // 进度改由既有构建状态区承担，用户不会被一个不可取消的模态框挡住。
    setStatus(getString(string.preparing))
    executeAsyncProvideError(buildVariantsProvider::invoke) { result, error ->
      if (result == null || error != null) {
        val msg = getString(string.msg_build_variants_fetch_failed)
        flashError(msg)
        log.error(msg, error)
        // 同步不会发起：丢弃挂起的深链文件请求，避免之后某次成功同步时误触发。
        drainPendingFileRequestOnMain()
        return@executeAsyncProvideError
      }

      com.tom.rv2ide.tasks
        .runOnUiThread { initializeProject(result) }
    }
  }

  fun initializeProject() {
    val currentVariants = buildVariantsViewModel._buildVariants.value

    // no information about the build variants is available
    // use the default variant selections
    if (currentVariants == null) {
      log.debug(
        "No variant selection information available. Default build variants will be selected.",
      )
      initializeProject(emptyMap())
      return
    }

    // variant selection information is available
    // but there are updated & unsaved variant selections
    // use the updated variant selections to initialize the project
    if (buildVariantsViewModel.updatedBuildVariants.isNotEmpty()) {
      val newSelections = currentVariants.toMutableMap()
      newSelections.putAll(buildVariantsViewModel.updatedBuildVariants)
      initializeProject {
        newSelections.mapToSelectedVariants().also {
          log.debug("Initializing project with new build variant selections: {}", it)
        }
      }
      return
    }

    // variant selection information is available but no variant selections have been updated
    // the user might be trying to sync the project from options menu
    // initialize the project with the existing selected variants
    initializeProject {
      log.debug("Re-initializing project with existing build variant selections")
      currentVariants.mapToSelectedVariants()
    }
  }

  /**
   * Initialize (sync) the project.
   *
   * @param buildVariants A map of project paths to the selected build variants.
   */
  fun initializeProject(buildVariants: Map<String, String>) {
    val manager = ProjectManagerImpl.getInstance()
    val projectDir = manager.projectDir
    if (!projectDir.exists()) {
      log.error("GradleProject directory does not exist. Cannot initialize project")
      // 所有提前 return 都必须 drain 挂起的深链文件请求，否则会遗留到下一次成功同步时误触发。
      drainPendingFileRequestOnMain()
      return
    }

    // 01 P1：编辑器开始打开项目时向插件回报。重复同步同一项目由 PluginWorkspaceEvents 去重；
    // 正在销毁的实例不回报，避免迟到的初始化把已关闭的项目重新打开。
    if (!isDestroying && !isFinishing) {
      com.tom.rv2ide.plugins.host.PluginWorkspaceReporter
        .projectOpened(projectDir)
    }

    if (editorViewModel.isInitializing) {
      log.warn("Project initialization already in progress. Skipping duplicate request.")
      drainPendingFileRequestOnMain()
      return
    }

    if (editorViewModel.isBuildInProgress) {
      log.warn("Build is already in progress. Cannot initialize project now.")
      drainPendingFileRequestOnMain()
      return
    }

    val initialized = manager.projectInitialized && manager.cachedInitResult != null
    log.debug("Is project initialized: {}", initialized)

    if (isFromSavedInstance && initialized && !shouldInitialize) {
      log.debug("Skipping init process because initialized && !wasInitializing")
      drainPendingFileRequestOnMain()
      return
    }

    ThreadUtils.runOnUiThread { preProjectInit() }

    val buildService = Lookup.getDefault().lookup(BuildService.KEY_BUILD_SERVICE)
    if (buildService == null) {
      log.error("No build service found. Cannot initialize project.")
      drainPendingFileRequestOnMain()
      return
    }

    // 原生工具链预检（PJA110 实测 2026-12-13）：工程引用本地缺失的 ndkVersion/cmake
    // 时，AGP 会去 dl.google.com fetch 清单——不可达网络下同步无限卡死
    // （Still waiting for package manifests…），可达网络下装回的也是 x86-64 包。
    // 先用 ACS 镜像把缺失版本装好；同步照常发起不阻塞，装完的 onInstalled 触发
    // 一次重同步兜回（首次同步在 AGP fetch 上卡住/失败的场景由此恢复）。
    com.tom.rv2ide.services.builder.NativeToolchainPreflight.ensureAsync(
      com.tom.rv2ide.tooling.api.CrossPlatformProject
        .resolve(projectDir)
        .gradleRoot,
    ) {
      // 主线程回调：仅在本次同步尚未完成时重发（避免成功后的重复同步）。
      if (editorViewModel.isInitializing) {
        log.info("[preflight] 镜像装好缺失工具链，重发同步：{}", projectDir.name)
        initializeProject()
      }
    }

    // 存量跨平台工程的无感依赖修复（PJA110「跨平台测试」实测 2026-12-14）：无感
    // 安装只覆盖创建时——修复上线前创建的工程每次点运行都被预检拦下「请手动
    // flutter pub get」。打开即自动装（幂等 + 进程内每工程只试一次），装完触发
    // re-sync；预检弹窗降级为兜底（用户在安装进行中就点构建时才出现）。
    com.tom.rv2ide.services.builder.CrossPlatformDependencyInstaller.ensureOnOpen(projectDir) {
      // 主线程回调：与 preflight 同判据——仅在本次同步还没完成时重发。
      if (editorViewModel.isInitializing) {
        log.info("[deps] 存量依赖装好，重发同步：{}", projectDir.name)
        initializeProject()
      }
    }

    // 多标签页切换项目后，新项目的连接可能还没有启动 tooling server。
    // 此时直接 initializeProject 会抛 ToolingServerNotStartedException（真机上是崩溃）。
    //
    // `ensureToolingServerStarted` 的约定是：返回 true 时**已同步**调用回调，返回 false
    // 时只登记回调。因此这里不能按返回值再发一次请求，否则已就绪的情况会初始化两遍。
    var handled = false
    val proceed = {
      if (!handled) {
        handled = true
        if (!isFinishing && !isDestroyed) {
          sendProjectInitRequest(manager, projectDir, buildVariants, initialized)
        } else {
          drainPendingFileRequestOnMain()
        }
      }
    }

    val gradleService = buildService as? GradleBuildService
    if (gradleService == null) {
      proceed()
    } else {
      gradleService.ensureToolingServerStarted {
        // 启动回调可能来自任意线程；切回主线程再发请求。
        com.tom.rv2ide.tasks
          .runOnUiThread { proceed() }
      }
    }
  }

  /** 把初始化请求发给 tooling server；调用前必须确保 server 已启动。 */
  private fun sendProjectInitRequest(
    manager: ProjectManagerImpl,
    projectDir: File,
    buildVariants: Map<String, String>,
    initialized: Boolean,
  ) {
    val buildService = Lookup.getDefault().lookup(BuildService.KEY_BUILD_SERVICE)
    if (buildService == null) {
      log.error("No build service found. Cannot initialize project.")
      drainPendingFileRequestOnMain()
      return
    }

    // 纯兜底：`performBuildTasks` 已把 BuildInProgressException 等转为 failedFuture，
    // 这里只防 buildService 实现侧的其他同步异常——本方法在主线程回调里执行，
    // 不 catch 会直接杀进程。只捕 Exception：OOM 等 Error 交还默认未捕获处理
    // （进程已不可靠，吞掉反而掩盖，审查 R5）。
    this.initializingFuture =
      try {
        if (shouldInitialize || (!isFromSavedInstance && !initialized)) {
          log.debug("Sending init request to tooling server..")
          buildService.initializeProject(createProjectInitParams(projectDir, buildVariants))
        } else {
          log.debug("Using cached initialize result as the project is already initialized")
          CompletableFuture.supplyAsync {
            log.warn("GradleProject has already been initialized. Skipping initialization process.")
            manager.cachedInitResult
          }
        }
      } catch (error: Exception) {
        log.error("Failed to send project init request to tooling server", error)
        ThreadUtils.runOnUiThread { postProjectInit(false, null) }
        return
      }

    this.initializingFuture!!.whenCompleteAsync { result, error ->
      releaseServerListener()

      if (result == null || !result.isSuccessful || error != null) {
        if (!CancelChecker.isCancelled(error)) {
          log.error("An error occurred initializing the project with Tooling API", error)
        }

        ThreadUtils.runOnUiThread { postProjectInit(false, result?.failure) }
        return@whenCompleteAsync
      }

      // 把**发起请求时**的项目路径带给回调。多标签页下回调可能晚于一次标签切换：
      // 此时 manager.activeSession() 已经是另一个项目，而 setupProject() 用的是
      // activeSession —— 不校验就会把 A 项目的同步结果写进 B 项目的会话。
      onProjectInitialized(result, projectDir.absolutePath)
    }
  }

  private fun createProjectInitParams(
    projectDir: File,
    buildVariants: Map<String, String>,
  ): InitializeProjectParams =
    InitializeProjectParams(
      projectDir.absolutePath,
      gradleDistributionParams,
      createAndroidParams(buildVariants),
    )

  private fun createAndroidParams(buildVariants: Map<String, String>): AndroidInitializationParams {
    if (buildVariants.isEmpty()) {
      return AndroidInitializationParams.DEFAULT
    }

    return AndroidInitializationParams(buildVariants)
  }

  private fun releaseServerListener() {
    // Release reference to server listener in order to prevent memory leak
    (Lookup.getDefault().lookup(BuildService.KEY_BUILD_SERVICE) as? GradleBuildService?)
      ?.setServerListener(null)
  }

  fun stopLanguageServers() {
    try {
      destroyLanguageServers(isChangingConfigurations)
    } catch (err: Throwable) {
      log.error("Unable to stop editor services. Please report this issue.", err)
    }
  }

  protected fun onGradleBuildServiceConnected(service: GradleBuildService) {
    log.info("Connected to Gradle build service")

    log.info("👋✨", "")
    log.info("    _    ____ ____      ")
    log.info("   / \\  / ___/ ___|   ")
    log.info("  / _ \\| |   \\___ \\  ")
    log.info(" / ___ \\ |___ ___) |   ")
    log.info("/_/   \\_\\____|____/   ")
    log.info("                        ")
    log.info("ACS Tooling API Revision 1.0            ")

    buildServiceConnection.onConnected = null
    editorViewModel.isBoundToBuildSerice = true
    Lookup.getDefault().update(BuildService.KEY_BUILD_SERVICE, service)
    service.setEventListener(mBuildEventListener)
    // 稳定观察者实例：已绑定服务被复用时本方法会再次执行，LiveData 对同一 owner 重复 add
    // 同一个观察者不会重复通知。
    service.internalBuildInProgress.observe(this, internalBuildObserver)

    if (!service.isToolingServerStarted()) {
      service.startToolingServer { pid ->
        try {
          memoryUsageWatcher.watchProcess(pid, PROC_GRADLE_TOOLING)
          resetMemUsageChart()
        } catch (e: Exception) {
          log.warn("Failed to watch tooling server process: ${e.message}")
        }

        service.metadata().whenComplete { metadata, err ->
          if (metadata == null || err != null) {
            log.error("Failed to get tooling server metadata")
            return@whenComplete
          }

          if (pid != metadata.pid) {
            log.warn(
              "Tooling server pid mismatch. Expected: {}, Actual: {}. Replacing memory watcher...",
              pid,
              metadata.pid,
            )
            try {
              memoryUsageWatcher.watchProcess(metadata.pid, PROC_GRADLE_TOOLING)
              resetMemUsageChart()
            } catch (e: Exception) {
              log.warn("Failed to watch tooling server process (metadata): ${e.message}")
            }
          }
        }

        initializeProject()
      }
    } else {
      initializeProject()
    }
  }

  /**
   * @param projectPath 发起本次同步请求时的项目路径。
   *
   * <p>多标签页下 `setupProject()` 与 `cachedInitResult` 都作用于**当前活跃会话**，
   * 而回调可能在用户切走之后才到。归属校验不通过时必须放弃这次结果：否则
   * A 项目的 workspace 会被装进 B 项目的会话，A 本身则永远停在「未同步」。
   * 放弃是安全的——用户切回 A 时 `applyProjectSwitch` 会看到
   * `projectInitialized == false` 并重新发起同步。
   */
  protected open fun onProjectInitialized(
    result: InitializeResult,
    projectPath: String,
  ) {
    val manager = ProjectManagerImpl.getInstance()

    val activePath =
      try {
        manager.activeSession()?.projectDir?.absolutePath
      } catch (e: Exception) {
        null
      }
    if (activePath == null || activePath != projectPath) {
      log.warn(
        "[ProjectTab] 放弃过期的同步结果：请求={} 当前活跃={}。切回该项目时会重新同步。",
        projectPath,
        activePath,
      )
      return
    }

    if (isFromSavedInstance && manager.projectInitialized && result == manager.cachedInitResult) {
      log.debug("Not setting up project as this a configuration change")
      // 配置变更重建不会走 postProjectInit：若挂有深链文件请求，这里补应用。
      com.tom.rv2ide.tasks.runOnUiThread {
        if (!isFinishing && !isDestroyed) {
          (this as? EditorHandlerActivity)?.applyPendingDeepLinkFileRequestNow()
        }
      }
      return
    }

    // 把结果与归属固定到**发起请求的会话**，而不是「当前活跃会话」：
    // 校验通过后用户仍可能在 setup 期间切走，此时 activeSession 会变。
    val targetSession =
      manager.sessionRegistry.find(java.io.File(projectPath))
        ?: run {
          log.warn("[ProjectTab] 项目会话已关闭，放弃同步结果：{}", projectPath)
          drainPendingFileRequestOnMain()
          return
        }
    val projectProxy =
      com.tom.rv2ide.lookup.Lookup
        .getDefault()
        .lookup(com.tom.rv2ide.projects.builder.BuildService.KEY_PROJECT_PROXY)
    if (projectProxy == null) {
      log.error("[ProjectTab] 项目代理缺失，无法 setup：{}", projectPath)
      com.tom.rv2ide.tasks
        .runOnUiThread { postProjectInit(false, null) }
      return
    }

    targetSession.cachedInitResult = result
    editorActivityScope.launch(Dispatchers.IO) {
      try {
        manager.setupProject(targetSession, projectProxy)
        val workspace = targetSession.workspace

        if (workspace == null) {
          com.tom.rv2ide.tasks.runOnUiThread {
            showProjectSetupFailedDialog(
              "Workspace initialization failed. The project structure could not be analyzed.",
              null,
            )
            postProjectInit(false, null)
          }
          return@launch
        }

        manager.notifyProjectUpdate(targetSession)
        updateBuildVariants(workspace.getAndroidVariantSelections())

        // 先收尾（清 isInitializing、更新状态），再把 workspace 推给语言服务器。
        //
        // `setActiveWorkspace` 会遍历所有 server 调 `setupWorkspace`：Kotlin 那条要
        // 重启语言服务器进程、重建 classpath 与 build watcher，可能耗时数十秒甚至
        // 卡住。原先它在 `postProjectInit` 之前，卡住时进度条永远转、状态永远停在
        // 「初始化项目」——真机实测（PJA110）就是这个现象。
        //
        // 语言服务器晚一点跟上没有副作用（补全/诊断短暂缺失），但 UI 卡在
        // 「初始化中」会让用户以为项目打不开。

        // 同步确实成功了：标记写在**目标会话**上，与是否在前台无关。
        // 不标记会让用户切回该项目时白跑一次完整的 Gradle 同步。
        targetSession.projectInitialized = true

        // 同步成功：记录本次为「重定向同步」，下次构建才允许使用重定向后的 buildDir。
        val tree = BuildOutputLocation.treeFor(noBackupFilesDir, File(projectPath))
        if (BuildPreferences.isPrivateBuildOutput) {
          BuildOutputLocation.recordRelocatingSync(tree)
        } else {
          // 工程目录模式同步成功：清掉旧的「已重定向同步」标记，切回私有目录时才能再次引导同步。
          BuildOutputLocation.clearRelocatingSync(tree)
        }

        // setup 期间用户可能又切走了：此时不能再把 UI 状态写给当前活跃项目，
        // 也不能把 LSP 路由到这个已经不在前台的 workspace。
        val stillActive = manager.activeSession() === targetSession
        com.tom.rv2ide.tasks.runOnUiThread {
          if (stillActive) {
            postProjectInit(true, null)
            reconcileBuildOutputSyncOffer(afterInit = true)
            removeOldBuildOutput()
          }
          // 不在前台时**不动** isInitializing：那个标志属于当前显示的项目，
          // 此刻它可能正为自己的同步在转进度条。
        }
        if (stillActive) {
          routeLanguageServers(workspace)
        } else {
          log.info("[ProjectTab] 同步完成但项目已不在前台，跳过 LSP 路由：{}", projectPath)
        }
      } catch (e: Exception) {
        log.error("Project setup failed", e)
        // 失败状态也属于目标会话：用户已切走时不能把它写到别的项目上。
        val stillActive = manager.activeSession() === targetSession
        com.tom.rv2ide.tasks.runOnUiThread {
          if (!stillActive) {
            log.warn("[ProjectTab] 同步失败但项目已不在前台，跳过错误弹窗：{}", projectPath)
            return@runOnUiThread
          }
          val errorMessage =
            when {
              e.message?.contains("workspace", ignoreCase = true) == true -> {
                "Failed to configure workspace: ${e.message}"
              }

              e.message?.contains("build", ignoreCase = true) == true -> {
                "Failed to build project model: ${e.message}"
              }

              else -> {
                "Project setup failed: ${e.message ?: "Unknown error occurred"}"
              }
            }
          showProjectSetupFailedDialog(errorMessage, e)
          postProjectInit(false, null)
        }
      }
    }
  }

  private fun showProjectSetupFailedDialog(
    errorMessage: String,
    exception: Exception?,
  ) {
    if (isFinishing || isDestroyed) {
      log.warn("Activity is finishing/destroyed. Cannot show error dialog.")
      return
    }

    val fullErrorDetails =
      buildString {
        appendLine("Error Message:")
        appendLine(errorMessage)
        appendLine()

        if (exception != null) {
          appendLine("Exception Details:")
          appendLine("Type: ${exception.javaClass.name}")
          appendLine("Message: ${exception.message}")
          appendLine()
          appendLine("Stack Trace:")
          appendLine(exception.stackTraceToString())

          var cause = exception.cause
          var depth = 1
          while (cause != null && depth < 5) {
            appendLine()
            appendLine("Caused by ($depth):")
            appendLine("Type: ${cause.javaClass.name}")
            appendLine("Message: ${cause.message}")
            appendLine(cause.stackTraceToString())
            cause = cause.cause
            depth++
          }
        }
      }

    try {
      val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
      val clip = android.content.ClipData.newPlainText("Project Setup Error", fullErrorDetails)
      clipboard.setPrimaryClip(clip)
      log.info("Error details copied to clipboard")
    } catch (e: Exception) {
      log.error("Failed to copy error to clipboard", e)
    }

    if (isFinishing || isDestroyed) {
      log.warn("Activity finished before showing dialog.")
      return
    }

    val builder = newMaterialDialogBuilder(this)
    builder.setTitle("Project Setup Failed")
    builder.setMessage(
      "The project could not be initialized properly.\n\n$errorMessage\n\nFull error details have been copied to clipboard.\n\nYou can try:\n• Update top level build.gradle\n• Syncing the project again\n• Checking if all required files are present\n• Restarting the IDE",
    )
    builder.setIcon(R.drawable.ic_error)
    builder.setCancelable(false)

    builder.setPositiveButton("Retry") { dialog, _ ->
      dialog.dismiss()
      if (!isFinishing && !isDestroyed) {
        initializeProject()
      }
    }

    builder.setNegativeButton("Close Project") { dialog, _ ->
      dialog.dismiss()
      if (!isFinishing && !isDestroyed) {
        confirmProjectClose()
      }
    }

    builder.setNeutralButton("View Error") { dialog, _ ->
      if (isFinishing || isDestroyed) {
        return@setNeutralButton
      }

      val errorBuilder = newMaterialDialogBuilder(this)
      errorBuilder.setTitle("Full Error Details")
      errorBuilder.setMessage(fullErrorDetails)
      errorBuilder.setPositiveButton("OK") { d, _ -> d.dismiss() }
      errorBuilder.setNeutralButton("Copy Again") { d, _ ->
        try {
          val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
          val clip = android.content.ClipData.newPlainText("Project Setup Error", fullErrorDetails)
          clipboard.setPrimaryClip(clip)
        } catch (e: Exception) {
          log.error("Failed to copy error to clipboard", e)
        }
      }
      errorBuilder.show()
    }

    try {
      if (!isFinishing && !isDestroyed) {
        builder.show()
      }
    } catch (e: WindowManager.BadTokenException) {
      log.error("Failed to show dialog - activity token invalid", e)
    }
  }

  protected open fun preProjectInit() {
    setStatus(getString(string.msg_initializing_project))
    editorViewModel.isInitializing = true
  }

  protected open fun postProjectInit(
    isSuccessful: Boolean,
    failure: TaskExecutionResult.Failure?,
  ) {
    val manager = ProjectManagerImpl.getInstance()
    if (!isSuccessful) {
      val initFailed = getString(string.msg_project_initialization_failed)
      setStatus(initFailed)

      val msg =
        when (failure) {
          PROJECT_DIRECTORY_INACCESSIBLE -> string.msg_project_dir_inaccessible
          PROJECT_NOT_DIRECTORY -> string.msg_file_is_not_dir
          PROJECT_NOT_FOUND -> string.msg_project_dir_doesnt_exist
          else -> null
        }?.let { "$initFailed: ${getString(it)}" }

      flashError(msg ?: initFailed)

      editorViewModel.isInitializing = false
      manager.projectInitialized = false
      return
    }

    initialSetup()
    setStatus(getString(string.msg_project_initialized))
    editorViewModel.isInitializing = false
    manager.projectInitialized = true

    if (mFindInProjectDialog?.isShowing == true) {
      mFindInProjectDialog!!.dismiss()
    }

    mFindInProjectDialog = null // Create the dialog again if needed

    // 02 Quick Build：同步完成后预热依赖图并开始收集会话状态（门控关闭时不做任何事）。
    observeQuickBuild()
    // 02 Quick Build：同步完成后安排后台预构建（延迟过项目打开时的争用尖峰；应用变体选择
    // 触发的重同步若会话已活跃则立即触发重配置）。
    scheduleQuickBuildPrebuild()
  }

  /**
   * 02 Quick Build：首次预热依赖图（IO 线程，构建读盘），并在会话活跃时把状态/消息/通知
   * 接到编辑器状态栏、flashbar 与工具栏刷新。门控关闭时直接返回，不触碰任何 Quick Build 资产。
   */
  private fun observeQuickBuild() {
    if (!QuickBuildGate.isEnabled()) return
    quickBuildCollectorJob?.cancel()
    quickBuildCollectorJob =
      editorActivityScope.launch(Dispatchers.Main.immediate) {
        val manager =
          withContext(Dispatchers.IO) {
            QuickBuildGraphWarmUp.INSTANCE.warmUp(this@ProjectHandlerActivity)
          } ?: return@launch
        // 02 Quick Build：把 Build Output 面板交给会话级叙述器（见 QuickBuildOutputNarrator），
        // 用户切到 proxy app 期间产生的行也会保留到回到编辑器时补上。
        com.tom.rv2ide.quickbuild.QuickBuildGraph
          .managerOrNull()
          ?.narrator
          ?.let(::bindQuickBuildOutput)
        launch {
          manager.status.collect { status ->
            invalidateOptionsMenu()
            showQuickBuildStatus(quickBuildStatusTracker.previous, status)
            quickBuildStatusTracker.record(status)
          }
        }
        launch {
          manager.userMessages.collect { message ->
            flashError(message.resolve(this@ProjectHandlerActivity))
          }
        }
        launch {
          manager.notices.collect { notice ->
            when (notice) {
              QuickBuildNotice.BUILD_CANCELLED -> {
                flashInfo(getString(com.tom.rv2ide.resources.R.string.quick_build_build_cancelled))
              }

              QuickBuildNotice.RELOAD_CRASHED -> {
                flashError(getString(com.tom.rv2ide.resources.R.string.quick_build_reload_crashed))
              }

              QuickBuildNotice.RELINK_STUCK -> {
                flashError(getString(com.tom.rv2ide.resources.R.string.quick_build_relink_stuck))
              }

              QuickBuildNotice.TEST_SOURCE_IGNORED -> {
                flashInfo(getString(com.tom.rv2ide.resources.R.string.quick_build_test_source_ignored))
              }

              QuickBuildNotice.STALE_COMPONENT_HELPERS -> {
                flashInfo(getString(com.tom.rv2ide.resources.R.string.quick_build_stale_component_helpers))
              }

              QuickBuildNotice.PROXY_APP_WONT_STAY_UP -> {
                showProxyAppWontStayUpDialog()
              }
            }
          }
        }
      }
  }

  /**
   * 02 Quick Build：安排打开工程后的后台预构建（延迟过项目打开的争用尖峰）。
   *
   * <p>会话已活跃（如应用变体选择触发的重同步）时立即触发——延迟它会让活跃会话继续热更进
   * 错误变体的 App。点击闪电按钮不经过这里：从 Idle 的点击直接 provisioning。
   */
  private fun scheduleQuickBuildPrebuild() {
    if (!QuickBuildGate.isEnabled()) return
    prebuildStagger.onProjectSynced(
      sessionIsLive = {
        val state = quickBuildSessionManager()?.state?.value
        state != null && state !is QuickBuildSessionState.Idle
      },
      fire = {
        // await 而非 sessionManagerOrNull：预热仍在进行时跳过的 fire 会让这次同步的预构建
        // 静默丢失。stagger 在自己的 scope（编辑器 Activity）上跑，关闭项目会丢弃仍在等
        // 预热的 fire；抛出的异常在那里被捕获，不会取消 scope。
        QuickBuildGraphWarmUp.INSTANCE
          .await()
          ?.onProjectSynced(GradleQuickBuildProvisioner.selectedVariantName())
      },
    )
  }

  /**
   * 02 Quick Build：把 Build Output 面板交给会话级叙述器（见 [QuickBuildOutputNarrator]），
   * 并在 Activity 销毁时收回。
   *
   * <p>刻意不用 repeatOnLifecycle 收集器：Build Output 是日志，用户切到 proxy app 期间跑的
   * 构建也必须出现在里面。unbind 与下次 bind 之间产生的行由叙述器暂存。
   */
  private fun bindQuickBuildOutput(narrator: QuickBuildOutputNarrator) {
    if (quickBuildNarratorSink != null) return
    val sink: (String) -> Unit = ::appendBuildOutput
    quickBuildNarratorSink = sink
    narrator.bind(sink)
    lifecycle.addObserver(
      object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) {
          narrator.unbind(sink)
          // 在 unbind 之后而不是和 onPause 里的 restartSession 并列：叙述器在自己的
          // scope 上按序投递，先 reset 再 unbind 会清空一个空队列而面板还绑着，teardown
          // 的行随后又排给下一个项目。只有项目真正关闭时才 reset——重建的 Activity
          // 会重新 bind，并想要中间产生的行。
          if (isDestroying) {
            val closing = quickBuildSessionManager()
            narrator.reset(untilQuiet = { closing?.awaitTeardown() })
          }
        }
      },
    )
  }

  /**
   * 02 Quick Build：「App 起不来」通知的对话框（唯一的操作是重启会话）。
   *
   * <p>这是唯一用对话框而不是 flashbar 的通知：用户陷入闭环（保存帮不上、重开 App 也没用），
   * 唯一出路埋在长按菜单里——flashbar 一闪而过会让用户卡死。
   */
  private fun showProxyAppWontStayUpDialog() {
    if (isFinishing || isDestroyed) {
      return
    }
    val shown =
      newMaterialDialogBuilder(this)
        .setTitle(com.tom.rv2ide.resources.R.string.quick_build_wont_stay_up_title)
        .setMessage(com.tom.rv2ide.resources.R.string.quick_build_wont_stay_up_message)
        .setPositiveButton(com.tom.rv2ide.resources.R.string.quick_build_wont_stay_up_restart, null)
        .setNegativeButton(com.tom.rv2ide.resources.R.string.quick_build_wont_stay_up_dismiss) {
          dialog,
          _,
          ->
          dialog.dismiss()
        }.show()
    val restart =
      QuickBuildWontStayUpRestart(
        // 与工具栏按钮、Restart session 菜单项同一道门：标准 Gradle 构建占着槽位时
        // 重启会拆掉热会话，随后的重配置又被 SlotBusy 拒绝，用户白白丢会话还被告知等待。
        // 每次点击时实时读，因为对话框会比任何一次读数活得更久。
        isBlockedByStandardBuild = {
          com.tom.rv2ide.actions.build.QuickBuildAction
            .isBlockedByStandardBuild()
        },
        explainBlocked = {
          flashInfo(getString(com.tom.rv2ide.resources.R.string.quick_build_standard_build_in_progress))
        },
        restartAndReprovision = { quickBuildSessionManager()?.restartSessionAndReprovision() },
        dismiss = shown::dismiss,
      )
    // 监听器设在按钮上而不是通过 setPositiveButton：Material 的监听器在按钮点击后先关闭对话框，
    // 一次不能执行的点击必须让通知留在屏幕上等能执行的那次。
    shown.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener { restart.onTapped() }
  }

  private fun showQuickBuildStatus(
    previous: QuickBuildStatus?,
    status: QuickBuildStatus,
  ) {
    when (val update = quickBuildStatusBarUpdate(previous, status)) {
      is QuickBuildStatusBarUpdate.Show -> {
        if (!update.onlyIfOwned || ownsQuickBuildStatus) {
          setStatus(getString(update.text, *update.args.toTypedArray()))
          ownsQuickBuildStatus = true
        }
      }

      QuickBuildStatusBarUpdate.Clear -> {
        if (ownsQuickBuildStatus) {
          ownsQuickBuildStatus = false
          setStatus("")
        }
      }

      null -> {}
    }
    when (val flash = quickBuildFlashes.next(previous, status)) {
      is QuickBuildFlash.Failure -> {
        flashError(flash.text)
      }

      is QuickBuildFlash.Recovery -> {
        flashSuccess(flash.text)
      }

      null -> {}
    }
  }

  /**
   * 把活跃 workspace 推给语言服务器；**不阻塞调用方**。
   *
   * <p>语言服务器是进程级的，多标签页下只有前台项目的 workspace 能推给它们，
   * 否则最后完成同步的后台项目会静默接管补全与诊断。但 `setupWorkspace` 可能是
   * 重操作（重启 LSP 进程、重建 classpath），绝不能让它挡住 UI 的收尾流程——
   * 真机上那会表现为「项目已初始化、进度条还在转」。
   */
  private fun routeLanguageServers(workspace: IWorkspace) {
    editorActivityScope.launch(Dispatchers.IO) {
      try {
        ILanguageServerRegistry.getDefault().setActiveWorkspace(workspace)
      } catch (err: Throwable) {
        log.warn("Failed to push active workspace to language servers", err)
      }
    }
  }

  /** 切回已同步的项目时复用其 variant 选择，避免重复同步。 */
  internal fun updateBuildVariants(buildVariants: Map<String, BuildVariantInfo>) {
    // avoid using the 'runOnUiThread' method defined in the activity
    com.tom.rv2ide.tasks.runOnUiThread {
      buildVariantsViewModel.buildVariants = buildVariants
      buildVariantsViewModel.resetUpdatedSelections()
    }
  }

  protected open fun createFindInProjectDialog(): AlertDialog? {
    val manager = ProjectManagerImpl.getInstance()
    if (manager.getWorkspace() == null) {
      log.warn("No root project model found. Is the project initialized?")
      flashError(getString(string.msg_project_not_initialized))
      return null
    }

    val moduleDirs =
      try {
        manager
          .getWorkspace()!!
          .getSubProjects()
          .stream()
          .map(GradleProject::projectDir)
          .collect(Collectors.toList())
      } catch (e: Throwable) {
        flashError(getString(string.msg_no_modules))
        emptyList()
      }

    return createFindInProjectDialog(moduleDirs)
  }

  protected open fun createFindInProjectDialog(moduleDirs: List<File>): AlertDialog? {
    val ui = WorkspaceViews(this)
    val binding = LayoutSearchProjectBinding.inflate(layoutInflater)
    ui.style.field(binding.input)
    ui.style.field(binding.filter)
    val srcDirs = moduleDirs.map { File(it, "src") }.filter { it.isDirectory }
    val chips =
      srcDirs.map { src ->
        Chip(this).apply {
          text = src.parentFile?.name
          isCheckable = true
          isChecked = true
          ui.style.chip(this)
          isCheckedIconVisible = true
          binding.modulesContainer.addView(this)
        }
      }

    fun updateSelection() {
      val count = chips.count { it.isChecked }
      binding.moduleCount.text = getString(string.ws_modules, count, chips.size)
      binding.selectAll.setText(if (count == chips.size) string.ws_clear else string.ws_select_all)
    }
    binding.selectAll.setTextColor(ui.style.hot)
    binding.selectAll.isEnabled = chips.isNotEmpty()
    binding.selectAll.setOnClickListener {
      val select = !chips.all { it.isChecked }
      chips.forEach { it.isChecked = select }
    }
    binding.modulesContainer.setOnCheckedStateChangeListener { _, _ -> updateSelection() }
    updateSelection()

    val dialog = newMaterialDialogBuilder(this).create()
    mFindInProjectDialog = dialog

    fun search() {
      val text =
        binding.input.editText!!
          .text
          .toString()
          .trim()
      if (text.isEmpty()) {
        flashError(string.msg_empty_search_query)
        return
      }
      val searchDirs = srcDirs.filterIndexed { i, _ -> chips[i].isChecked }
      if (searchDirs.isEmpty()) {
        flashError(string.msg_select_search_modules)
        return
      }
      val extensions =
        binding.filter.editText!!
          .text
          .toString()
          .split('|')
          .map { it.trim() }
          .filter { it.isNotEmpty() }
      dialog.dismiss()
      val request = ProjectSearchRequest(text, searchDirs, extensions)
      val manager = PluginHostRuntime.getManager()
      // 01 P2：在 UI 线程启动插件搜索（契约要求），等待放到后台，不阻塞内置搜索/界面。
      val pendingPlugins =
          PluginProjectSearchBridge.start(manager, request) { pluginId ->
            // 失败回调可能在后台等待线程；recordPluginCrash 会触碰 UI 管理器，须切回主线程。
            runOnUiThread { manager?.recordPluginCrash(pluginId) }
          }
      val generation = ++searchGeneration
      getProgressSheet(string.msg_searching_project)?.show(supportFragmentManager, "search_in_project_progress")
      RecursiveFileSearcher.searchRecursiveAsync(text, extensions, searchDirs) { results ->
        if (generation == searchGeneration) {
          handleSearchResults(results, emptyList())
          if (pendingPlugins.hasWork) {
            TaskExecutor.executeAsync({ pendingPlugins.await() }) { outcome ->
              if (generation == searchGeneration) {
                handleSearchResults(results, outcome?.sections.orEmpty())
              }
            }
          }
        }
      }
    }
    with(ui) {
      val body =
        column().apply {
          addView(
            row(
              getString(string.menu_find_project),
              IProjectManager
                .getInstance()
                .projectDirOrNull
                ?.name
                .orEmpty(),
              R.drawable.ic_search,
              end = icon(R.drawable.ic_close, android.R.string.cancel) { dialog.cancel() },
            ) {}.apply {
              background = null
              isClickable = false
            },
          )
          addView(binding.root, android.widget.LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 1f))
          addView(
            line().apply {
              setPadding(dp(17), dp(8), dp(17), dp(16))
              addView(button(android.R.string.cancel, false) { dialog.cancel() })
              addView(
                button(string.menu_find, click = ::search).apply { setIconResource(R.drawable.ic_search) },
                weight().apply { marginStart = dp(10) },
              )
            },
          )
        }
      dialog.setView(body)
    }
    dialog.setOnShowListener {
      requestBottomSheetHeaderHide(BOTTOM_SHEET_HIDE_REASON_FIND_DIALOG)
      dialog.window?.apply {
        setGravity(Gravity.BOTTOM)
        setBackgroundDrawable(ui.style.shape(ui.style.page, 26, bottom = false))
        setLayout(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
      }
    }

    mFindInProjectDialog?.setOnDismissListener {
      releaseBottomSheetHeaderHide(BOTTOM_SHEET_HIDE_REASON_FIND_DIALOG)
    }

    return mFindInProjectDialog
  }

  private fun initialSetup() {
    val manager = ProjectManagerImpl.getInstance()
    GeneralPreferences.recordOpenedProject(manager.projectDirPath)
    try {
      val workspace = manager.getWorkspace()
      if (workspace == null) {
        log.warn("GradleProject not initialized. Skipping initial setup...")
        return
      }

      var projectName = workspace.getRootProject().name
      if (projectName.isEmpty()) {
        projectName = manager.projectDir.name
      }

      // supportActionBar!!.subtitle = projectName
      // supportActionBar!!.setTitle("AndroidCS")
    } catch (th: Throwable) {
      // ignored
    }
  }

  private fun closeProject(manualFinish: Boolean) {
    if (manualFinish) {
      // if the user is manually closing the project,
      // save the opened files cache
      // this is needed because in this case, the opened files cache will be empty
      // when onPause will be called.
      saveOpenedFiles()

      // reset the lastOpenedProject if the user explicitly chose to close the project
      // 会话可能已被关闭，projectDir 会抛异常，因此用 projectDirOrNull。
      IProjectManager.getInstance().projectDirOrNull?.absolutePath?.let {
        GeneralPreferences.forgetOpenedProject(it)
      }
      // 多标签页：还有其它项目开着时，不能清掉「启动时自动打开」的项目，
      // 否则用户关掉一个标签后，下次启动就不会自动打开任何项目。
      if (ProjectManagerImpl.getInstance().allSessions().size <= 1) {
        GeneralPreferences.lastOpenedProject = GeneralPreferences.NO_OPENED_PROJECT
      }
    }

    // Make sure we close files
    // This will make sure that file contents are not erased.
    doCloseAll {
      if (manualFinish) {
        finish()
      }
    }
  }

  /** 关闭项目确认框是否正在显示（深链并发守卫用）。 */
  @Volatile
  private var projectCloseInProgress = false

  /** 供子类深链路由检查：关闭确认框显示期间拒绝新的项目切换。 */
  internal val isProjectCloseDialogShowing: Boolean
    get() = projectCloseInProgress

  private fun confirmProjectClose() {
    if (projectCloseInProgress) {
      flashError(getString(string.msg_project_close_in_progress))
      return
    }
    projectCloseInProgress = true
    val builder = newMaterialDialogBuilder(this)
    builder.setTitle(string.title_confirm_project_close)
    builder.setMessage(string.msg_confirm_project_close)
    builder.setNegativeButton(string.no, null)
    builder.setPositiveButton(string.yes) { dialog, _ ->
      dialog.dismiss()
      closeProject(true)
    }
    val dialog = builder.create()
    // 任何关闭路径（按钮/返回/配置变更销毁）都清掉守卫，不能卡在 true。
    dialog.setOnDismissListener { projectCloseInProgress = false }
    dialog.show()
  }

  private fun initLspClient() {
    if (!IDELanguageClientImpl.isInitialized()) {
      IDELanguageClientImpl.initialize(this as EditorHandlerActivity)
    }
    connectClient(IDELanguageClientImpl.getInstance())
  }

  open fun getProgressSheet(msg: Int): ProgressSheet? {
    doDismissSearchProgress()

    mSearchingProgress =
      ProgressSheet().also {
        it.isCancelable = false
        it.setMessage(getString(msg))
        it.setSubMessageEnabled(false)
      }

    return mSearchingProgress
  }
}
