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
import androidx.annotation.StringRes
import com.tom.rv2ide.resources.R
import com.tom.rv2ide.lookup.Lookup
import com.tom.rv2ide.projects.IProjectManager
import com.tom.rv2ide.projects.android.AndroidModule
import com.tom.rv2ide.projects.builder.BuildService
import com.tom.rv2ide.quickbuild.data.FileGenerationStore
import com.tom.rv2ide.quickbuild.data.ProxyAppInfo
import com.tom.rv2ide.quickbuild.data.QuickBuildProjectLayout
import com.tom.rv2ide.quickbuild.domain.reload.GenerationTracker
import com.tom.rv2ide.quickbuild.domain.reload.RealIdInstall
import com.tom.rv2ide.quickbuild.domain.session.QuickBuildMessage
import com.tom.rv2ide.quickbuild.service.provision.InstallOutcome
import com.tom.rv2ide.quickbuild.service.provision.InstalledPackages
import com.tom.rv2ide.quickbuild.service.provision.ProvisionOutcome
import com.tom.rv2ide.quickbuild.service.provision.ProxyAppInstaller
import com.tom.rv2ide.quickbuild.service.provision.ProxyAppRebuildOutcome
import com.tom.rv2ide.quickbuild.service.provision.QuickBuildProvisioner
import com.tom.rv2ide.services.builder.BuildInProgressException
import com.tom.rv2ide.services.builder.GradleBuildService
import com.tom.rv2ide.tooling.api.QuickBuildConfig
import com.tom.rv2ide.tooling.api.messages.result.TaskExecutionResult
import com.tom.rv2ide.utils.ReleaseAssets
import java.io.File
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.BooleanSupplier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

/**
 * Why a proxy app build is running, which fixes whether it stamps a fresh baseline generation
 * (concurrency.md rule 2).
 */
internal enum class ProxyAppBuildPurpose(
    /** Allocate the next generation from the project's persistent counter and stamp the APK. */
    val stampBaseline: Boolean,
) {
  /** The first provision; its APK is installed, so it stamps. */
  PROVISION(true),

  /** The eager warm-up; its APK is never installed, so it must not stamp. */
  PREBUILD(false),

  /** A rebaseline; its APK is reinstalled, so it stamps. */
  REBASELINE(true),
}

/**
 * Real-Gradle side of quick-build provisioning: stages the bundled artifacts, runs the proxy app
 * build through [BuildService.executeTasks], reads the report the Gradle plugin writes, and hands
 * the proxy app to [installer]. It installs under the project's real applicationId, so before
 * installing over an existing package it checks the built signing cert against the installed one
 * and refuses loud on a mismatch rather than clobbering a third-party install.
 *
 * <p>Ported from CodeOnTheGo `GradleQuickBuildProvisioner`, adapted to ACS's
 * `BuildService.executeTasks(tasks, arguments)` (per-build `-P` arguments, no
 * `TaskExecutionMessage`/`GradleBuildParams`).
 */
class GradleQuickBuildProvisioner(
    private val context: Context,
    private val paths: EnvironmentQuickBuildPaths,
    private val installer: ProxyAppInstaller,
    private val packages: InstalledPackages,
    /** SHA-256 of an APK file's signing cert; app wiring uses PackageManager. */
    private val apkCertSha256: (File) -> String? = { null },
    /**
     * Allocates the generation stamped into a provision/rebaseline build, from the SAME
     * persistent per-project counter hot deploys draw from. Injectable for tests.
     */
    private val nextBaselineGeneration: suspend (File) -> Long = { projectRoot ->
      GenerationTracker.open(FileGenerationStore.forProject(projectRoot)).next()
    },
    /**
     * Stages the bundled proxy-app build inputs and downloads the compiler daemon on demand.
     * Injectable for tests. Returns false when the daemon is not available yet and this run is
     * not allowed to download it (background prebuild; the first tap fetches it).
     */
    private val stage:
        (Context, EnvironmentQuickBuildPaths, Boolean, ReleaseAssets.Progress?, BooleanSupplier?) ->
            Boolean =
        { ctx, paths, allowDownload, progress, cancelled ->
          QuickBuildArtifactStager.stage(ctx, paths, progress, cancelled, allowDownload)
        },
    /**
     * Reads whoever holds the device's single Gradle slot, through the same [Lookup] key the
     * IDE's own build guards read. Called per use, never cached.
     */
    private val lookupBuildService: () -> BuildService? = {
      Lookup.getDefault().lookup(BuildService.KEY_BUILD_SERVICE)
    },
    /** The open project's model. Injectable for tests. */
    private val lookupProjectManager: () -> IProjectManager = { IProjectManager.getInstance() },
    /**
     * Build Output 叙述器：proxy app 构建期间把进度行与失败原因写入 Build Output
     * （内部构建期间编辑器的构建监听器被抑制，这是唯一能看到进度的出口）。可为 null（测试）。
     */
    private val narrator: QuickBuildOutputNarrator? = null,
) : QuickBuildProvisioner {

  override suspend fun provision(): ProvisionOutcome {
    unsupportedProjectTypeFailure()?.let {
      return ProvisionOutcome.Failure(QuickBuildMessage.Literal(context.getString(it)))
    }

    // A busy Gradle slot folds into the same failure as any other: from Idle the next tap
    // re-provisions, so there is no parked state to defer into (unlike [rebuildProxyApp]).
    val buildResult =
        when (val built = runProxyAppBuild(ProxyAppBuildPurpose.PROVISION)) {
          is ProxyAppBuildResult.Ready -> {
            built
          }

          is ProxyAppBuildResult.Failed -> {
            return ProvisionOutcome.Failure(
                built.message?.let(QuickBuildMessage::Literal)
                    ?: QuickBuildMessage.Literal(context.getString(R.string.quick_build_setup_failed)),
            )
          }

          ProxyAppBuildResult.SlotBusy -> {
            // Not a setup failure: nothing is wrong with the project, another build just holds
            // the one Gradle slot. Say so; the fix is only to wait and tap again.
            return ProvisionOutcome.Failure(
                QuickBuildMessage.Literal(context.getString(R.string.quick_build_slot_busy))
            )
          }
        }
    val (proxyApp, projectRoot, moduleDir) = buildResult

    QuickBuildProjectSupport
        .noLaunchableActivityMessage(proxyApp.entryActivity)
        ?.let { return ProvisionOutcome.Failure(QuickBuildMessage.Literal(context.getString(it))) }
    installRefusal(proxyApp)?.let { return ProvisionOutcome.Failure(it) }

    val uid =
        when (val installed = installer.ensureInstalled(proxyApp.apk, proxyApp.proxyAppPackage)) {
          is InstallOutcome.Failed -> {
            return ProvisionOutcome.Failure(installed.message)
          }

          is InstallOutcome.ConfirmationNotGiven -> {
            return ProvisionOutcome.Failure(installed.message)
          }

          is InstallOutcome.Installed -> {
            installed.uid
          }
        }

    return ProvisionOutcome.Success(
        proxyApp = proxyApp,
        proxyAppUid = uid,
        layout =
            QuickBuildProjectLayout(
                projectRoot = projectRoot,
                appModuleDir = moduleDir,
                classpath = proxyApp.classpath,
                extraSourceRoots = proxyApp.sourceRoots,
                stableIdsFile = proxyApp.stableIdsFile,
                libraryResourceFlats = proxyApp.libraryResourceFlats,
            ),
        variantName = buildResult.variantName,
        baselineGeneration = buildResult.baselineGeneration,
    )
  }

  override suspend fun prebuildProxyApp() {
    // Eager warm-up: run the proxy app build, install nothing - nothing reaches the device
    // before the user confirms, so no clobber can happen.
    if (unsupportedProjectTypeFailure() != null) {
      log.warn("Quick Build unsupported for this project type; skipping the proxy app prebuild")
      return
    }
    if (runProxyAppBuild(ProxyAppBuildPurpose.PREBUILD) !is ProxyAppBuildResult.Ready) {
      log.warn("Eager quick-build proxy app build did not complete; the first tap retries")
    }
  }

  override suspend fun rebuildProxyApp(): ProxyAppRebuildOutcome {
    unsupportedProjectTypeFailure()?.let {
      return ProxyAppRebuildOutcome.Failure(QuickBuildMessage.Literal(context.getString(it)))
    }

    val buildResult =
        when (val built = runProxyAppBuild(ProxyAppBuildPurpose.REBASELINE)) {
          is ProxyAppBuildResult.Ready -> {
            built
          }

          // Nothing ran, so this is not a build failure: the session parks back and retries
          // later WITHOUT spending its bounded auto-retry budget.
          ProxyAppBuildResult.SlotBusy -> {
            return ProxyAppRebuildOutcome.BuildSlotBusy
          }

          is ProxyAppBuildResult.Failed -> {
            return ProxyAppRebuildOutcome.Failure(
                built.message?.let(QuickBuildMessage::Literal)
                    ?: QuickBuildMessage.RebuildFailed,
            )
          }
        }

    QuickBuildProjectSupport
        .noLaunchableActivityMessage(buildResult.proxyApp.entryActivity)
        ?.let { return ProxyAppRebuildOutcome.Failure(QuickBuildMessage.Literal(context.getString(it))) }
    installRefusal(buildResult.proxyApp)?.let { return ProxyAppRebuildOutcome.Failure(it) }

    // The installer skips when the rebuilt APK is byte-identical to what is installed (common
    // when a gradle edit did not change the proxy app), so a proxy app rebuild only re-prompts
    // the user when the APK really changed.
    return when (
        val installed =
            installer.ensureInstalled(
                buildResult.proxyApp.apk,
                buildResult.proxyApp.proxyAppPackage,
            )
    ) {
      is InstallOutcome.Failed -> {
        ProxyAppRebuildOutcome.Failure(installed.message)
      }

      is InstallOutcome.ConfirmationNotGiven -> {
        ProxyAppRebuildOutcome.InstallNotConfirmed(installed.message)
      }

      is InstallOutcome.Installed -> {
        ProxyAppRebuildOutcome.Success(
            proxyApp = buildResult.proxyApp,
            proxyAppUid = installed.uid,
            baselineGeneration = buildResult.baselineGeneration,
            layout =
                QuickBuildProjectLayout(
                    projectRoot = buildResult.projectRoot,
                    appModuleDir = buildResult.moduleDir,
                    classpath = buildResult.proxyApp.classpath,
                    extraSourceRoots = buildResult.proxyApp.sourceRoots,
                    stableIdsFile = buildResult.proxyApp.stableIdsFile,
                    libraryResourceFlats = buildResult.proxyApp.libraryResourceFlats,
                ),
        )
      }
    }
  }

  /**
   * Quick Build can't provision a plugin project (its artifact is a `.cgp`, not a runnable
   * app) - checked up front so this fails fast with a friendly message instead of a raw Gradle
   * `TaskSelectionException` from the proxy app build.
   */
  @StringRes
  private fun unsupportedProjectTypeFailure(): Int? =
      QuickBuildProjectSupport.unsupportedProjectTypeMessage(isPluginProject())

  private fun isPluginProject(): Boolean {
    val dir = runCatching { lookupProjectManager().projectDirOrNull }.getOrNull() ?: return false
    return File(dir, "libs/plugin-api.jar").exists() && File(dir, "build.gradle.kts").exists()
  }

  /**
   * The authoritative safety check between the proxy app build and the install: a package
   * already occupying the real applicationId with a different signing cert was not built by
   * this device's IDE, so refuse rather than clobber a third-party install whose data an
   * update cannot preserve.
   */
  private fun installRefusal(proxyApp: ProxyAppInfo): QuickBuildMessage? {
    val realAppId = proxyApp.proxyAppPackage
    if (packages.uid(realAppId) == null) return null
    val installedCert = packages.signingCertSha256(realAppId)
    val builtCert = apkCertSha256(proxyApp.apk)
    return RealIdInstall
        .signatureRefusal(
            realApplicationId = realAppId,
            realAppInstalled = true,
            installedCertSha256 = installedCert,
            builtCertSha256 = builtCert,
        )
        ?.also {
          log.warn(
              "Refusing to install the Quick Build proxy app over {}: installed cert {} != built cert {}",
              realAppId,
              installedCert,
              builtCert,
          )
        }
  }

  /**
   * Outcome of one proxy-app-build attempt. [SlotBusy] is split out from [Failed] because the
   * caller's recovery differs: a proxy app rebuild retry defers (nothing ran, so nothing is
   * owed a retry charge or an error banner), while a real failure is reported.
   */
  private sealed interface ProxyAppBuildResult {
    /** A proxy app that built and parsed, with the paths a session needs to work from. */
    data class Ready(
        val proxyApp: ProxyAppInfo,
        val projectRoot: File,
        val moduleDir: File,
        /** The Build Variants selection this build ran, so the session can record it. */
        val variantName: String,
        /** The generation stamped into this build's APK; 0 for an unstamped prebuild. */
        val baselineGeneration: Long,
    ) : ProxyAppBuildResult

    /** Another Gradle build owns the single slot, so nothing ran. */
    data object SlotBusy : ProxyAppBuildResult

    /**
     * [message] replaces the caller's generic wording when the cause is one the user can act on.
     * Null keeps the generic "proxy app build failed" for genuine build failures.
     */
    data class Failed(
        val message: String? = null,
    ) : ProxyAppBuildResult
  }

  /**
   * Runs the proxy app build and parses setup.json; logs on every non-[ProxyAppBuildResult.Ready].
   */
  private suspend fun runProxyAppBuild(purpose: ProxyAppBuildPurpose): ProxyAppBuildResult {
    try {
      // Checked BEFORE any work, as well as immediately before executeTasks below.
      if (lookupBuildService()?.isBuildInProgress == true) {
        log.info("A Gradle build is already in progress; not staging for the Quick Build proxy app build")
        return ProxyAppBuildResult.SlotBusy
      }
      val narration = narrator?.proxyAppBuildNarration()
      val stageJob = currentCoroutineContext()[Job]
      val staged =
          try {
            withContext(Dispatchers.IO) {
              stage(
                  context,
                  paths,
                  purpose != ProxyAppBuildPurpose.PREBUILD,
                  downloadProgress(narration),
                  BooleanSupplier { stageJob?.isActive == false },
              )
            }
          } catch (e: InterruptedIOException) {
            if (stageJob?.isActive == false) throw CancellationException()
            throw e
          } catch (e: QuickBuildArtifactStager.DaemonDownloadException) {
            log.error("Quick Build compiler download failed", e)
            narration?.note("could not download the Quick Build compiler: ${e.message}")
            return ProxyAppBuildResult.Failed(
                context.getString(R.string.quick_build_daemon_download_failed, e.message ?: ""),
            )
          }
      if (!staged) {
        log.info("Quick Build daemon is not downloaded yet; skipping this run")
        return ProxyAppBuildResult.Failed()
      }

      val projectManager = lookupProjectManager()
      val projectRoot = File(projectManager.projectDirPath)

      // The project model only exists once the IDE's Gradle sync has populated it, and a tap
      // during sync is common. Queue behind the sync rather than failing.
      if (!awaitProjectModel { projectManager.getWorkspace() != null }) {
        log.error("Project model still unavailable after {} ms; giving up", PROJECT_MODEL_TIMEOUT_MS)
        return ProxyAppBuildResult.Failed(
            context.getString(R.string.quick_build_waiting_for_sync),
        )
      }

      val module =
          quickBuildModule(projectManager)
              ?: run {
                log.error("No Android module found for the Quick Build proxy app build")
                return ProxyAppBuildResult.Failed(
                    context.getString(R.string.quick_build_no_app_module),
                )
              }
      val moduleDir = moduleDir(projectRoot, module.path)

      val variantName = module.getSelectedVariant()?.name ?: QuickBuildTaskPaths.DEFAULT_VARIANT
      QuickBuildProjectSupport.nonDebuggableVariantMessage(variantName)?.let { refusal ->
        log.error("Quick Build needs a debuggable variant; '{}' is selected", variantName)
        return ProxyAppBuildResult.Failed(context.getString(refusal, variantName))
      }

      val buildService =
          lookupBuildService()
              ?: run {
                log.error("Build service unavailable for the Quick Build proxy app build")
                return ProxyAppBuildResult.Failed()
              }

      // Ensure the tooling server for the current project is up before executing tasks;
      // executeTasks throws ToolingServerNotStartedException otherwise.
      if (!awaitToolingServer(buildService)) {
        log.error("Tooling server did not become available for the Quick Build proxy app build")
        return ProxyAppBuildResult.Failed()
      }

      // Allocated (and persisted) before the build runs, from the same counter hot deploys draw
      // from, so the installed baseline is strictly older than every later deploy.
      val baselineGeneration = if (purpose.stampBaseline) nextBaselineGeneration(projectRoot) else null
      val gradleArgs =
          listOfNotNull(
              "-P${QuickBuildConfig.PROPERTY_QUICK_BUILD_ENABLED}=true",
              "-P${QuickBuildConfig.PROPERTY_QUICK_BUILD_RUNTIME_AAR}=" +
                  paths.runtimeAar.absolutePath,
              baselineGeneration?.let {
                "-P${QuickBuildConfig.PROPERTY_QUICK_BUILD_BASELINE_GENERATION}=$it"
              },
              // Quick Build 专用 init script：把随包插件 jar 加入 buildscript classpath 并
              // apply QuickBuildPlugin。作为按次参数传给 Gradle，不改用户工程、不影响其他构建。
              "--init-script",
              paths.initScript.absolutePath,
          )
      val taskName = QuickBuildTaskPaths.assembleVariant(module.path, variantName)

      // One Gradle build at a time on the device, checked as late as possible.
      if (buildService.isBuildInProgress) {
        log.info("A Gradle build is already in progress; not starting the Quick Build proxy app build")
        return ProxyAppBuildResult.SlotBusy
      }

      // proxy app 构建与用户 Standard Run 走同一条 executeTasks 路径，而 GradleBuildService
      // 只有一个编辑器事件监听器——不用内部构建括号包住，预构建/首次 tap 会把编辑器的构建
      // UI 整个驱动一遍（首次构建提示、输出面板、Run 按钮变成“取消构建”而点下去取消的是
      // Quick Build 自己的构建）。括号跨越 await（不只是 executeTasks 调用），因为监听器
      // 回调都在 future 完成前到达。
      val gradleService = buildService as? GradleBuildService
      val progressListener = narration?.let { n -> { line: String -> n.progress(line) } }
      val runBuild: suspend () -> TaskExecutionResult? = {
        withContext(Dispatchers.IO) {
          buildService.executeTasks(listOf(taskName), gradleArgs).get()
        }
      }
      val result =
          try {
            if (gradleService != null) {
              gradleService.withInternalBuild(progressListener, runBuild)
            } else {
              runBuild()
            }
          } catch (e: CancellationException) {
            throw e
          } catch (e: java.util.concurrent.ExecutionException) {
            if (e.cause is BuildInProgressException) {
              log.info("A Gradle build took the slot first; the Quick Build proxy app build was refused")
              return ProxyAppBuildResult.SlotBusy
            }
            log.error("Quick-build proxy app build failed to execute '{}'", taskName, e.cause ?: e)
            val captured = gradleService?.takeInternalBuildOutput().orEmpty()
            narration?.failure(captured)
            return ProxyAppBuildResult.Failed(quickBuildProxyAppFailureSummary(captured))
          } catch (e: Throwable) {
            log.error("Quick-build proxy app build failed to execute '{}'", taskName, e)
            val captured = gradleService?.takeInternalBuildOutput().orEmpty()
            narration?.failure(captured)
            return ProxyAppBuildResult.Failed(quickBuildProxyAppFailureSummary(captured))
          }

      if (result == null || !result.isSuccessful) {
        log.error("Quick-build proxy app build failed: {}", result?.failure)
        // 上面的内部构建括号抑制了编辑器的构建监听器，而 result.failure 只是一个枚举——
        // 被捕获的 Gradle 输出是原因唯一存在的地方，写进 Build Output 或摘要，否则用户
        // 只被告知“构建失败”却看不到为什么。
        val captured = gradleService?.takeInternalBuildOutput().orEmpty()
        narration?.failure(captured)
        return ProxyAppBuildResult.Failed(quickBuildProxyAppFailureSummary(captured))
      }

      // Variant-scoped, matching where the Gradle plugin writes it.
      val reportFile = QuickBuildTaskPaths.setupJson(module.buildDir, variantName)
      if (!reportFile.isFile) {
        log.error("{} not found after the proxy app build", reportFile)
        return ProxyAppBuildResult.Failed(
            context.getString(R.string.quick_build_variant_setup_missing, variantName),
        )
      }

      val proxyApp =
          ProxyAppInfo.parse(reportFile.readText(), projectRoot)
              ?: run {
                log.error("Unparseable setup.json at {}", reportFile)
                return ProxyAppBuildResult.Failed()
              }

      // 02 阶段 4：Compose 编译插件已随包并接线（setup.json composeEnabled → daemon
      // compilerPlugins），但尚未真机验证。按设计「未验证的边界不得默认启用」明确拒绝，
      // 不让用户进入可能编译失败或行为不一致的路径；验证通过后移除本检查即可。
      if (proxyApp.composeEnabled) {
        log.warn("Quick Build does not support Jetpack Compose projects yet; refusing the session")
        return ProxyAppBuildResult.Failed(context.getString(R.string.quick_build_compose_unsupported))
      }

      return ProxyAppBuildResult.Ready(
          proxyApp,
          projectRoot,
          moduleDir,
          variantName,
          baselineGeneration ?: 0L,
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Throwable) {
      log.error("Quick-build proxy app build failed", e)
      return ProxyAppBuildResult.Failed()
    }
  }

  /**
   * Turns the on-demand compiler daemon download into throttled Build Output lines. Only called
   * when a download actually starts (cached/staged daemon skips it entirely).
   */
  private fun downloadProgress(
      narration: QuickBuildOutputNarrator.ProxyAppBuildNarration?,
  ): ReleaseAssets.Progress? {
    if (narration == null) return null
    val lastBucket = AtomicInteger(-1)
    return object : ReleaseAssets.Progress {
      override fun onProgress(read: Long, total: Long) {
        val percent = if (total > 0) ((read * 100) / total).toInt() else -1
        val bucket = if (percent < 0) -1 else percent / 10
        if (bucket == lastBucket.get()) return
        lastBucket.set(bucket)
        val size =
            if (total > 0) {
              "${ReleaseAssets.sizeText(read)} / ${ReleaseAssets.sizeText(total)}"
            } else {
              ReleaseAssets.sizeText(read)
            }
        narration.note(
            "downloading the Quick Build compiler: $size" +
                if (percent >= 0) " ($percent%)" else "",
        )
      }

      override fun onSource(host: String, fileName: String, total: Long, connectMs: Long) {
        lastBucket.set(-1)
        narration.note(
            "downloading the Quick Build compiler from $host (${ReleaseAssets.sizeText(total)})",
        )
      }
    }
  }

  /** Starts or waits for the current project's tooling server; true when it is ready. */
  private suspend fun awaitToolingServer(buildService: BuildService): Boolean {
    val gradleService = buildService as? GradleBuildService
    if (gradleService == null) {
      return buildService.isToolingServerStarted()
    }
    if (gradleService.ensureToolingServerStarted(null)) {
      return true
    }
    repeat(TOOLING_SERVER_WAIT_POLLS) {
      if (buildService.isToolingServerStarted()) return true
      delay(TOOLING_SERVER_WAIT_POLL_MS)
    }
    return buildService.isToolingServerStarted()
  }

  /**
   * Hands a cancellation to the Gradle build currently running through the tooling server.
   */
  override fun cancelProxyAppBuild(): Boolean {
    val buildService =
        lookupBuildService()
            ?: return false
    if (!buildService.isBuildInProgress) return false
    if (buildService.isUserVisibleBuildInProgress) {
      log.warn("Refusing to cancel: the in-flight Gradle build is the user's, not Quick Build's")
      return false
    }
    return try {
      buildService.cancelCurrentBuild()
      true
    } catch (e: Throwable) {
      log.warn("Could not cancel the Quick Build proxy app build", e)
      false
    }
  }

  /** `:app` -> `<root>/app`; nested paths (`:feature:home`) map to nested dirs. */
  private fun moduleDir(
      projectRoot: File,
      gradlePath: String,
  ): File =
      if (gradlePath == ":" || gradlePath.isBlank()) {
        projectRoot
      } else {
        File(projectRoot, gradlePath.trim(':').replace(':', File.separatorChar))
      }

  companion object {
    private val log = LoggerFactory.getLogger("QB-Provisioner")

    private const val TOOLING_SERVER_WAIT_POLLS = 240
    private const val TOOLING_SERVER_WAIT_POLL_MS = 500L

    /**
     * The module Quick Build provisions: the first Android application module, and failing that
     * the first Android module at all.
     */
    internal fun quickBuildModule(manager: IProjectManager = IProjectManager.getInstance()): AndroidModule? {
      val modules = runCatching { manager.getWorkspace()?.androidProjects()?.toList() }.getOrNull()
      return modules?.firstOrNull { it.isApplication } ?: modules?.firstOrNull()
    }

    /**
     * The Build Variants selection Quick Build would build right now, or null when the project
     * model has no module to ask - during a sync, or for a project with no Android module.
     */
    fun selectedVariantName(): String? =
        runCatching { quickBuildModule()?.getSelectedVariant()?.name }.getOrNull()

    /** How long a tap waits for the IDE's Gradle sync to publish the project model. */
    const val PROJECT_MODEL_TIMEOUT_MS = 180_000L

    private const val PROJECT_MODEL_POLL_MS = 250L

    /**
     * Suspends until [isReady] returns true, or [timeoutMs] elapses. Returns whether it became
     * ready. [sleep] is injected so tests drive it on virtual time instead of real delays.
     */
    suspend fun awaitProjectModel(
        timeoutMs: Long = PROJECT_MODEL_TIMEOUT_MS,
        pollMs: Long = PROJECT_MODEL_POLL_MS,
        sleep: suspend (Long) -> Unit = { delay(it) },
        isReady: () -> Boolean,
    ): Boolean {
      if (isReady()) {
        return true
      }
      log.info("Project model not ready; waiting up to {} ms for the sync to finish", timeoutMs)
      var waited = 0L
      while (waited < timeoutMs) {
        sleep(pollMs)
        waited += pollMs
        if (isReady()) {
          log.info("Project model became available after {} ms", waited)
          return true
        }
      }
      return false
    }
  }
}
