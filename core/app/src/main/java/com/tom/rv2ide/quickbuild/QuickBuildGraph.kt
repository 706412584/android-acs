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

package com.tom.rv2ide.quickbuild

import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.tom.rv2ide.lookup.Lookup
import com.tom.rv2ide.projects.IProjectManager
import com.tom.rv2ide.projects.builder.BuildService
import com.tom.rv2ide.projects.internal.ProjectManagerImpl
import com.tom.rv2ide.quickbuild.data.DaemonProcessClient
import com.tom.rv2ide.quickbuild.data.QuickBuildDaemon
import com.tom.rv2ide.quickbuild.domain.telemetry.QuickBuildMetricsSink
import com.tom.rv2ide.quickbuild.service.deploy.DeployChannel
import com.tom.rv2ide.quickbuild.service.deploy.DeploySender
import com.tom.rv2ide.quickbuild.service.deploy.ProxyAppConnections
import com.tom.rv2ide.quickbuild.service.provision.InstallLaunchResult
import com.tom.rv2ide.quickbuild.service.provision.InstalledPackages
import com.tom.rv2ide.quickbuild.service.provision.ProxyAppInstaller
import com.tom.rv2ide.quickbuild.service.provision.QuickBuildClobberCheck
import com.tom.rv2ide.quickbuild.service.session.QuickBuildHistoryStore
import com.tom.rv2ide.quickbuild.service.session.QuickBuildSessionManager
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

/**
 * 02 Quick Build 的手工依赖图（替代 CoGo 的 Koin `QuickBuildModule`，见设计 §3.5 / §4.7）。
 *
 * <p>所有单例都是惰性的——但「惰性」只意味着在第一次闪电按钮点击之前不启动 daemon 进程、
 * 不绑定 host service。解析 session manager 本身不轻：构造函数会读 SharedPreferences 与
 * noBackupFilesDir，init 块安装 daemon 死亡监听并在会话线程上起若干 collector。因此主线程
 * 只读 [sessionManagerOrNull]，图由 [QuickBuildGraphWarmUp] 在 IO 线程首次构建。
 *
 * <p>关闭实验门控时不得调用 [build]（[QuickBuildGraphWarmUp] 已做检查）。
 */
object QuickBuildGraph {
  private val log = LoggerFactory.getLogger("QB-Graph")

  @Volatile private var built: Manager? = null

  /** 构建好的依赖图。 */
  class Manager internal constructor(
      val sessionManager: QuickBuildSessionManager,
      val provisioner: GradleQuickBuildProvisioner,
      val clobberCheck: QuickBuildClobberCheck,
      val installer: ProxyAppInstaller,
      val narrator: QuickBuildOutputNarrator,
      val deferral: GenerateSourcesDeferral,
      val metrics: QuickBuildMetricsSink,
  ) {
    val status get() = sessionManager.status
    val state get() = sessionManager.state
    val userMessages get() = sessionManager.userMessages
    val notices get() = sessionManager.notices
  }

  val isBuilt: Boolean
    get() = built != null

  fun managerOrNull(): Manager? = built

  val sessionManagerOrNull: QuickBuildSessionManager?
    get() = built?.sessionManager

  val deferralOrNull: GenerateSourcesDeferral?
    get() = built?.deferral

  val clobberCheckOrNull: QuickBuildClobberCheck?
    get() = built?.clobberCheck

  /** 构建（或返回已有的）依赖图。必须在非主线程调用。 */
  @Synchronized
  fun build(context: Context): Manager {
    built?.let { return it }
    val appContext = context.applicationContext
    val paths = EnvironmentQuickBuildPaths(appContext)
    val daemon: QuickBuildDaemon =
        DaemonProcessClient(
            paths = paths,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        )
    // The Android-instantiated QuickBuildHostService writes into the same process-wide registry,
    // so the graph must bind exactly that instance.
    val connections = ProxyAppConnections.INSTANCE
    val deploy: DeploySender = DeployChannel(connections)
    val packages: InstalledPackages = AndroidInstalledPackages(appContext)
    val historyStore: QuickBuildHistoryStore =
        PreferencesQuickBuildHistoryStore(
            context = appContext,
            projectPath = { runCatching { IProjectManager.getInstance().projectDirPath }.getOrNull() },
        )
    val clobberCheck = QuickBuildClobberCheck(packages)

    lateinit var installer: ProxyAppInstaller
    installer =
        ProxyAppInstaller(
            packages = packages,
            broadcasts = QuickBuildInstallBroadcasts.broadcasts,
            canShowConfirmDialog = {
              ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            },
            launchInstallSession = { apk ->
              when (
                  val result =
                      withContext(Dispatchers.Main) {
                        QuickBuildInstallSession.launch(appContext, apk)
                      }
              ) {
                is InstallLaunchResult.Started -> InstallLaunchResult.Started(result.sessionId)
                InstallLaunchResult.TooManySessions -> InstallLaunchResult.TooManySessions
                InstallLaunchResult.Failed -> InstallLaunchResult.Failed
              }
            },
            abandonSession = { sessionId ->
              QuickBuildInstallSession.abandonSession(appContext, sessionId)
            },
            sweepStaleSessions = {
              QuickBuildInstallSession.abandonMySessions(
                  context = appContext,
                  onBeforeAbandon = installer::recordAbandonedSession,
              )
            },
        )

    val narrator =
        QuickBuildOutputNarrator(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate))
    val provisioner =
        GradleQuickBuildProvisioner(
            context = appContext,
            paths = paths,
            installer = installer,
            packages = packages,
            apkCertSha256 = { apk -> ApkSigningCert.sha256(appContext, apk) },
            narrator = narrator,
        )
    val deferral =
        GenerateSourcesDeferral(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            runBuild = {
              val buildService = Lookup.getDefault().lookup(BuildService.KEY_BUILD_SERVICE)
              if (
                  buildService == null ||
                      !buildService.isToolingServerStarted() ||
                      buildService.isBuildInProgress
              ) {
                false
              } else {
                ProjectManagerImpl.getInstance().generateSources()
                true
              }
            },
        )
    val metrics: QuickBuildMetricsSink =
        CompositeQuickBuildMetricsSink(QuickBuildOutputMetricsSink(narrator))

    val manager =
        QuickBuildSessionManager(
            daemon = daemon,
            deploy = deploy,
            provisioner = provisioner,
            connections = connections,
            paths = paths,
            historyStore = historyStore,
            // The orchestrator's ordering guarantee requires a single-threaded dispatcher; a
            // dedicated thread keeps session work off Main and off the shared pools.
            dispatcher =
                Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "QuickBuildSession") }
                    .asCoroutineDispatcher(),
            metrics = metrics,
            launcher = AndroidProxyAppLauncher(appContext),
            nowMillis = SystemClock::elapsedRealtime,
            // The proxy app runtime serves deployed assets through a ResourcesLoader
            // AssetsProvider, which is API 30+. Below that an asset edit would be extracted and
            // never read, so those edits rebaseline instead.
            assetsLiveReloadable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R,
            // API 28/29 的 LegacyResourceSwap 真机实测不生效（addAssetPath 被接受但查表仍命中原始
            // APK），资源编辑改走 FullGradleBuild 重建，保持 never-stale（02 阶段 2 结论）。
            resourcesLiveReloadable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R,
            sweepInstallSessions = {
              QuickBuildInstallSession.abandonMySessions(
                  context = appContext,
                  onBeforeAbandon = installer::recordAbandonedSession,
              )
            },
        )
    // Narration must be scoped to the session, not to an activity on screen: an activity-scoped
    // collector misses every generation produced while the editor is not up.
    narrator.attach(manager.status)
    // The resource-save deferral keys off the same state stream the status surfaces read;
    // attach is idempotent.
    deferral.attach(manager.state)

    QuickBuildSaveHook.ensureRegistered()

    val graph = Manager(manager, provisioner, clobberCheck, installer, narrator, deferral, metrics)
    built = graph
    // Resource-save generateSources is deferred while a live session runs (routed through the
    // deferral); with the graph down the default direct call stays in place.
    ProjectManagerImpl.getInstance().resourceChangeBuild = {
      GenerateSourcesDeferral.notifyResourceSaved()
    }
    log.info("Quick Build graph built")
    return graph
  }

  fun resetForTest() {
    built = null
  }
}
