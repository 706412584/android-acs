package com.tom.rv2ide.services.localmodel

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Process
import androidx.core.content.ContextCompat
import com.tom.rv2ide.R
import com.tom.rv2ide.ai.protocol.ModelCancellationToken
import com.tom.rv2ide.ai.protocol.ModelConfig
import com.tom.rv2ide.services.localmodel.assets.LocalModelAsset
import com.tom.rv2ide.services.localmodel.assets.LocalModelCatalog
import com.tom.rv2ide.services.localmodel.assets.LocalModelFiles
import com.tom.rv2ide.services.localmodel.contract.LocalModelEndpoint
import com.tom.rv2ide.services.localmodel.contract.LocalModelRunTarget
import com.tom.rv2ide.services.localmodel.contract.LocalModelTarget
import com.tom.rv2ide.services.localmodel.install.LocalModelApt
import com.tom.rv2ide.services.localmodel.preflight.LocalModelPreflight
import com.tom.rv2ide.services.localmodel.runtime.LocalModelLaunchOptions
import com.tom.rv2ide.services.localmodel.runtime.LocalModelRuntime
import java.io.File
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal class LocalModelManager private constructor(private val app: Context) {
  private val folder = File(app.filesDir, "ai/local-models")
  val catalog by lazy { LocalModelCatalog(app) }
  val hub by lazy { com.tom.rv2ide.services.localmodel.assets.LocalModelHub() }
  val files = LocalModelFiles(folder)
  val apt = LocalModelApt(app, File(folder, "apt"))
  private val runtime = LocalModelRuntime(File(folder, "run"), Process.myPid())
  // PR_SET_PDEATHSIG 绑定创建者线程。使用常驻单线程，整个进程生命周期不换线程。
  private val worker = Executors.newSingleThreadExecutor { Thread(it, "acs-llama-worker") }
  private val network = app.getSystemService(ConnectivityManager::class.java)
  private val state = MutableStateFlow(Status(Stage.STOPPED))
  val status = state.asStateFlow()

  enum class Stage(val active: Boolean) {
    STOPPED(false), CHECKING(true), RUNTIME_DOWNLOAD(true), RUNTIME_INSTALL(true),
    DOWNLOADING(true), VERIFYING(true), STARTING(true), READY(true), STOPPING(true), PAUSED(false), FAILED(false),
  }

  data class Status(
      val stage: Stage,
      val runTarget: LocalModelRunTarget? = null,
      val received: Long = 0,
      val total: Long = 0,
      val detail: String? = null,
  )

  private class Operation(val target: LocalModelRunTarget, val asset: LocalModelAsset,
      val allowInstall: Boolean, val meteredApproval: Boolean) {
    val token = ModelCancellationToken()
    @Volatile var stopping = false
    var dispatched = false
    var session: LocalModelRuntime.Session? = null
    var request: ModelCancellationToken? = null
  }

  private var active: Operation? = null

  fun isMetered(): Boolean = network?.isActiveNetworkMetered != false

  @Synchronized
  fun ownsOrReservesPort(): Boolean = active != null || runtime.hasLiveChild()

  fun blocksExternal(baseUrl: String?): Boolean =
      LocalModelEndpoint.conflictsWithListener(baseUrl) && ownsOrReservesPort()

  @Synchronized
  fun requestStart(asset: LocalModelAsset, allowInstall: Boolean, meteredApproval: Boolean): LocalModelRunTarget? {
    if (catalog.find(asset.target.id) != asset) return null
    active?.let { return it.target.takeIf { target -> !it.stopping && target.model == asset.target } }
    val target = LocalModelRunTarget(asset.target, UUID.randomUUID().toString())
    val op = Operation(target, asset, allowInstall, meteredApproval)
    active = op
    state.value = Status(Stage.CHECKING, target)
    try {
      ContextCompat.startForegroundService(app, Intent(app, LocalModelService::class.java)
          .putExtra(LocalModelService.EXTRA_GENERATION, target.generation))
    } catch (_: Exception) {
      active = null
      state.value = Status(Stage.FAILED, target, detail = "无法启动内置模型前台服务。请从应用内重试。")
      return null
    }
    return target
  }

  @Synchronized
  fun dispatch(generation: String) {
    val op = active?.takeIf { it.target.generation == generation && !it.dispatched } ?: return
    op.dispatched = true
    worker.execute { run(op) }
  }

  fun stop(generation: String? = null) {
    val tokens = synchronized(this) {
      val op = active?.takeIf { generation == null || it.target.generation == generation } ?: return
      if (op.stopping) return
      op.stopping = true
      state.value = Status(Stage.STOPPING, op.target)
      listOfNotNull(op.token, op.request)
    }
    // disconnect 在某些 HTTP 实现上可能短暂阻塞，不在 UI/Service 主线程执行。
    Thread({ tokens.forEach { runCatching(it::cancel) } }, "acs-llama-cancel").apply { isDaemon = true; start() }
  }

  /** 只停止用户确认时看到的那一代。期间若已有新任务，不等它结束再执行旧的切换。 */
  suspend fun stopAndAwaitRelease(target: LocalModelRunTarget): Boolean {
    stop(target.generation)
    val stopped = withTimeoutOrNull(180_000) {
      status.first { it.runTarget != target || !it.stage.active }
    }
    return stopped?.runTarget == target && !ownsOrReservesPort()
  }

  @Synchronized
  fun readyTarget(model: LocalModelTarget): LocalModelRunTarget? = active?.takeIf {
    !it.stopping && it.session?.isAlive() == true && it.target.model == model
  }?.target

  @Synchronized
  fun whileReady(target: LocalModelRunTarget, action: () -> Boolean): Boolean =
      readyTarget(target.model) == target && action()

  @Synchronized
  fun acquire(target: LocalModelRunTarget, token: ModelCancellationToken): ModelConfig? {
    val op = active?.takeIf { !it.stopping && it.target == target && it.session?.isAlive() == true } ?: return null
    if (token.isCancelled || (op.request != null && op.request !== token)) return null
    op.request = token
    val session = checkNotNull(op.session)
    return ModelConfig.managedLocal(LocalModelEndpoint.PROVIDER_ID, op.asset.name, "本地模型", session.key,
        target.model.alias, target.model.contextTokens, op.asset.allowReadTool) {
      synchronized(this) { active === op && !op.stopping && op.request === token && !token.isCancelled && session.isAlive() }
    }
  }

  @Synchronized
  fun release(token: ModelCancellationToken) {
    val op = active ?: return
    if (op.request === token) op.request = null
  }

  fun measure(target: LocalModelRunTarget, token: ModelCancellationToken): Double? {
    val (threads, config) = synchronized(this) {
      val session = active?.session?.takeIf { it.target == target } ?: return null
      session.threads to (acquire(target, token) ?: return null)
    }
    try {
      val sample = runtime.measure(config, target, token) ?: return null
      return synchronized(this) {
        if (!config.isManagedLocalReady) return null
        val seconds = sample.secondsPerToken
        measurements().edit().putLong(measurementKey(target.model, threads), seconds.toRawBits()).apply()
        seconds
      }
    } finally {
      release(token)
    }
  }

  @Synchronized
  fun measuredSeconds(model: LocalModelTarget, candidateThreads: Int): Pair<Double, Int>? {
    val threads = active?.session?.takeIf { it.target.model == model }?.threads ?: candidateThreads
    val bits = measurements().getLong(measurementKey(model, threads), 0L)
    return Double.fromBits(bits).takeIf { it.isFinite() && it > 0 }?.let { it to threads }
  }

  private fun measurements() = app.getSharedPreferences("acs_local_model_speed", Context.MODE_PRIVATE)

  private fun measurementKey(model: LocalModelTarget, threads: Int) =
      "${apt.version}:${model.sha256}:${model.contextTokens}:cpu-f16:$threads"

  @Synchronized
  fun delete(asset: LocalModelAsset): Boolean {
    val op = active
    if (op != null && (op.asset.target == asset.target || state.value.stage != Stage.READY)) return false
    if (op == null && runtime.hasLiveChild()) return false
    files.delete(asset)
    catalog.forget(asset)
    return true
  }

  private fun run(op: Operation) {
    val target = op.target
    val asset = op.asset
    var terminal = Status(Stage.STOPPED, target)
    try {
      fun cancelled(): Boolean = op.stopping || op.token.isCancelled
      fun checkCancelled() { if (cancelled()) throw CancellationException() }
      fun permittedNetwork() = op.meteredApproval || !isMetered()
      checkCancelled()
      val device = LocalModelPreflight.device(app)
      if (!device.arm64) throw Failure(app.getString(R.string.acs_local_abi_block))
      if (apt.prefixState() != LocalModelApt.PrefixState.READY) throw Failure("ACS 终端底座未就绪。未修改现有环境。")
      val runtimeFile = apt.verifiedExecutable(::cancelled)
      publish(op, Stage.VERIFYING)
      val modelFile = files.verified(asset, ::cancelled)
      if (runtimeFile == null || modelFile == null) {
        if (!op.allowInstall) throw Failure("本地运行时或模型未通过校验，请在本地模型管理中安装或修复。")
        val preflight = LocalModelPreflight.assess(asset, device,
            if (modelFile != null) 0 else files.remaining(asset, includeInstalled = false),
            if (runtimeFile != null) 0 else apt.downloadBytes + 64L * 1024 * 1024)
        preflight.installBlock?.let { throw Failure(app.getString(it.messageRes)) }
      }
      val executable = runtimeFile ?: run {
        publish(op, Stage.RUNTIME_DOWNLOAD)
        apt.install(::cancelled, ::permittedNetwork) { publish(op, Stage.RUNTIME_INSTALL) }
      }
      val file = modelFile ?: run {
        publish(op, Stage.DOWNLOADING, asset.bytes - files.remaining(asset, includeInstalled = false), asset.bytes)
        files.download(asset, op.token, ::permittedNetwork) { received, total ->
          publish(op, if (received == total) Stage.VERIFYING else Stage.DOWNLOADING, received, total)
        }
      }
      checkCancelled()
      if (asset.community != null) {
        val info = file.inputStream().buffered().use {
          com.tom.rv2ide.services.localmodel.assets.GgufMetadata.read(it, ::checkCancelled)
        }
        if (info.kvBytesPerToken != asset.kvBytesPerTokenF16) throw Failure("模型元数据与安装记录不一致，未启动模型。")
      }
      val current = LocalModelPreflight.device(app)
      LocalModelPreflight.assess(asset, current, 0, 0).startBlock?.let { block ->
        // 文件已校验落盘。内存暂时不足只延后启动，不把成功安装报成失败。
        if (op.allowInstall && block == LocalModelPreflight.Block.AVAILABLE_RAM) {
          terminal = Status(Stage.STOPPED, target, detail = app.getString(R.string.acs_local_installed_not_started))
          return
        }
        throw Failure(app.getString(block.messageRes))
      }
      publish(op, Stage.STARTING)
      val session = runtime.start(executable, file, target, LocalModelLaunchOptions(current.threads), op.token)
      synchronized(this) {
        checkCancelled()
        if (!session.isAlive()) throw Failure("内置模型进程已退出。")
        op.session = session
        state.value = Status(Stage.READY, target)
      }
      while (!cancelled() && !session.waitForExit(250L)) { /* 同一线程保有进程，等待退出或停止。 */ }
      if (!cancelled()) throw Failure("内置模型进程意外退出。已保留已安装模型，请手动重试。")
    } catch (e: CancellationException) {
      // 手动暂停和计费网络切换可能同时被传输线程观察到，手动暂停不提示网络变更。
      terminal = Status(Stage.PAUSED, target, detail = e.message.takeUnless { op.stopping })
    } catch (e: Failure) {
      terminal = Status(Stage.FAILED, target, detail = e.message)
    } catch (e: java.io.IOException) {
      terminal = if (op.stopping) Status(Stage.PAUSED, target)
          else Status(Stage.FAILED, target, detail = e.message?.takeUnless { it.contains('/') || it.contains('\\') }
              ?: "内置模型读写或启动失败。")
    } catch (_: Exception) {
      terminal = Status(Stage.FAILED, target, detail = "内置模型未能安装或启动，请重试。")
    } finally {
      val token = synchronized(this) { op.session = null; op.request.also { op.request = null } }
      // 先停进程，令挂起的 HTTP 读返回；不影响其它 Agent 或终端任务。
      if (runCatching(runtime::stop).isFailure) {
        terminal = Status(Stage.FAILED, target, detail = "内置模型进程未正常退出，未启动其它进程。")
      }
      runCatching { token?.cancel() }
      synchronized(this) {
        active = null
        state.value = terminal
      }
    }
  }

  @Synchronized
  private fun publish(op: Operation, stage: Stage, received: Long = 0, total: Long = 0) {
    if (active === op && !op.stopping) state.value = Status(stage, op.target, received, total)
  }

  private class Failure(message: String) : Exception(message)

  companion object {
    @Volatile private var instance: LocalModelManager? = null

    @JvmStatic
    fun get(context: Context): LocalModelManager = instance ?: synchronized(this) {
      instance ?: LocalModelManager(context.applicationContext).also { instance = it }
    }
  }
}
