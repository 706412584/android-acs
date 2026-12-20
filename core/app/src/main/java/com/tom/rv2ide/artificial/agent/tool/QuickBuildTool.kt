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
package com.tom.rv2ide.artificial.agent.tool

import android.content.Context
import com.blankj.utilcode.util.ActivityUtils
import com.tom.rv2ide.actions.build.QuickBuildAction
import com.tom.rv2ide.activities.editor.EditorHandlerActivity
import com.tom.rv2ide.ai.tool.BaseTool
import com.tom.rv2ide.ai.tool.ToolContext
import com.tom.rv2ide.ai.tool.api.ToolCategory
import com.tom.rv2ide.ai.tool.api.ToolDisplayCategory
import com.tom.rv2ide.ai.tool.api.ToolNames
import com.tom.rv2ide.ai.tool.api.ToolResult
import com.tom.rv2ide.quickbuild.QuickBuildGate
import com.tom.rv2ide.quickbuild.QuickBuildGraphWarmUp
import com.tom.rv2ide.quickbuild.domain.reload.BuildDiagnostic
import com.tom.rv2ide.quickbuild.domain.session.QuickBuildStatus
import com.tom.rv2ide.quickbuild.domain.session.SessionFailure
import com.tom.rv2ide.quickbuild.domain.session.toTone
import com.tom.rv2ide.quickbuild.service.session.QuickBuildSessionManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.slf4j.LoggerFactory

/**
 * AI 的 Quick Build 闭环工具。
 *
 * <p>Quick Build 是用户手动点闪电按钮才会用到的能力；在此之前 AI 只知道
 * `gradle_build → install_apk → launch_app → logcat_read` 的完整构建闭环，每次迭代都要
 * 等 Gradle 和重装。本工具把已有的 [QuickBuildSessionManager] 暴露给模型：
 *
 * <ul>
 *   <li>`start`：保存打开文件 → 检查门控/项目/变体 → 触发一次 tap → 等到 Ready/失败；
 *   <li>`status`：读取当前会话状态、generation、失败原因；
 *   <li>`wait`：等待当前 provisioning/building 结束；
 *   <li>`stop`：取消当前构建（等同用户点停止）。
 * </ul>
 *
 * <p>tap 本身复用 [QuickBuildAction.launchTap]，因此保存、clobber 确认、变体/插件工程检查
 * 与工具栏按钮完全一致；本工具不做第二套逻辑。
 */
class QuickBuildTool(
  private val appContext: Context,
) : BaseTool() {
  private val log = LoggerFactory.getLogger(QuickBuildTool::class.java)

  override fun getName(): String = ToolNames.QUICK_BUILD

  override fun getDescription(): String =
    "Quick Build 热重载闭环：代码/资源/资产改动不需要 Gradle 重装。action=start 在项目编辑器中" +
      "启动一次 Quick Build（首次会做完整 proxy app 构建，可能 2-3 分钟；之后保存即增量热更）；" +
      "action=status 查看状态；action=wait 等待当前构建；action=stop 停止。迭代 UI/逻辑/资源时" +
      "优先用它；manifest、依赖、Compose、release 或 native 变更仍用 gradle_build。" +
      "start/wait 返回 generation、状态和失败原因，失败时可按提示回退完整构建。"

  override fun getCategory(): ToolCategory = ToolCategory.SYSTEM

  override fun getDisplayCategory(): ToolDisplayCategory = ToolDisplayCategory.GENERIC

  override fun needsConfirmation(): Boolean = true

  override fun getParameters(): JSONObject =
    JSONObject()
      .put("type", "object")
      .put(
        "properties",
        JSONObject()
          .put(
            "action",
            JSONObject()
              .put("type", "string")
              .put("enum", JSONArray(listOf("start", "status", "wait", "stop")))
              .put("description", "start=启动并等待就绪；status=查看状态；wait=等待当前构建；stop=停止"),
          ).put(
            "timeout_seconds",
            JSONObject()
              .put("type", "integer")
              .put("minimum", 10)
              .put("maximum", 1800)
              .put("description", "start/wait 最长等待秒数，默认 600；首次全量构建建议 ≥600"),
          ),
      ).put("required", JSONArray(listOf("action")))

  override fun execute(
    input: JSONObject,
    context: ToolContext,
  ): ToolResult {
    val action = input.optString("action", "status").trim().lowercase()
    val timeoutSec = input.optLong("timeout_seconds", 600L).coerceIn(10L, 1800L)
    // 该接口用空串表示「无需拦截」，只有非空才是真正的项目不一致。
    context.getProjectMismatchReason()?.takeIf { it.isNotBlank() }?.let { return error(it) }
    if (!QuickBuildGate.isEnabled()) {
      return error("Quick Build 未启用：请在开发者选项里开启 Quick Build（或创建 debug 旗标文件）")
    }
    return try {
      runBlocking {
        when (action) {
          "start" -> start(timeoutSec)
          "status" -> status()
          "wait" -> waitForSettled(timeoutSec)
          "stop" -> stop()
          else -> error("未知 action '$action'；可用 start/status/wait/stop")
        }
      }
    } catch (e: Throwable) {
      log.error("Quick Build tool failed: action={}", action, e)
      error("Quick Build 调用失败：${e.message ?: e.javaClass.simpleName}")
    }
  }

  private suspend fun start(timeoutSec: Long): ToolResult {
    val manager = sessionManager() ?: return error("Quick Build 初始化失败（门控关闭或图形未构建）")
    // 不能只看栈顶：AI 可能在 AssistantFullscreenActivity 里，编辑器仍在活动栈中。
    val activity =
      withContext(Dispatchers.Main.immediate) {
        ActivityUtils
          .getActivityList()
          .filterIsInstance<EditorHandlerActivity>()
          .firstOrNull { !it.isFinishing && !it.isDestroyed }
      } ?: return error("Quick Build 需要在打开的项目编辑器中使用；当前没有可用的编辑器界面")
    QuickBuildAction.disabledReason(activity)?.let { return error("Quick Build 当前不可用：$it") }

    val before = manager.status.value
    val startGeneration = generationOf(before)
    val outcome = CompletableDeferred<QuickBuildAction.Companion.TapOutcome>()
    val tapJob =
      withContext(Dispatchers.Main.immediate) {
        QuickBuildAction.launchTap(activity, manager) { outcome.complete(it) }
      } ?: return error("已有 Quick Build 操作正在进行，请稍后再试")

    val tapResult =
      withTimeoutOrNull(TAP_TIMEOUT_MS) { outcome.await() }
        ?: return error("Quick Build 启动超时：保存或替换确认阶段未完成")
    when (tapResult) {
      QuickBuildAction.Companion.TapOutcome.STARTED -> Unit
      QuickBuildAction.Companion.TapOutcome.SAVE_FAILED -> return error("保存打开的文件失败，未启动 Quick Build")
      QuickBuildAction.Companion.TapOutcome.ACTIVITY_GONE -> return error("编辑器已关闭，未启动 Quick Build")
      QuickBuildAction.Companion.TapOutcome.DECLINED -> return error("用户取消了替换已安装应用的确认")
    }

    // 等一个新状态出现：首次会立刻进入 Provisioning；已有会话可能先短暂保持 UpToDate。
    val began =
      withTimeoutOrNull(START_OBSERVE_MS) {
        manager.status.first { status -> isWork(status) || isSettledAfterTap(status, before, startGeneration) }
      } ?: return ok(statusJson(manager.status.value, "no-op").toString())
    if (!isWork(began)) return ok(statusJson(began, "done").toString())

    var settled =
      withTimeoutOrNull(timeoutSec * 1000L) {
        manager.status.first { status -> !isWork(status) }
      } ?: return error("等待 Quick Build 完成超时（${timeoutSec}s），当前：${label(manager.status.value)}")

    // 代理应用没在运行时，构建能完成但部署没有去处。界面会要求用户再点一次闪电按钮
    // 把应用拉起来；AI 场景自动做这一次重试，避免把「需要启动应用」当成交付失败。
    val failure = (settled as? QuickBuildStatus.Failed)?.failure
    if (failure is SessionFailure.DeployError && failure.appNotRunning) {
      log.info("Quick Build: proxy app is not running; retrying the tap once to launch it")
      val retryOutcome = CompletableDeferred<QuickBuildAction.Companion.TapOutcome>()
      val retryJob =
        withContext(Dispatchers.Main.immediate) {
          QuickBuildAction.launchTap(activity, manager) { retryOutcome.complete(it) }
        }
      val retryTap =
        if (retryJob == null) {
          null
        } else {
          withTimeoutOrNull(TAP_TIMEOUT_MS) { retryOutcome.await() }
        }
      if (retryTap == QuickBuildAction.Companion.TapOutcome.STARTED) {
        val retryBegan =
          withTimeoutOrNull(20_000L) {
            manager.status.first { status -> isWork(status) || status is QuickBuildStatus.UpToDate }
          }
        if (retryBegan != null) {
          settled =
            if (isWork(retryBegan)) {
              withTimeoutOrNull(timeoutSec * 1000L) {
                manager.status.first { status -> !isWork(status) }
              } ?: retryBegan
            } else {
              retryBegan
            }
        }
      }
    }
    return ok(statusJson(settled, "done").toString())
  }

  private suspend fun status(): ToolResult {
    val manager = sessionManager() ?: return error("Quick Build 初始化失败（门控关闭或图形未构建）")
    return ok(statusJson(manager.status.value, "status").toString())
  }

  private suspend fun waitForSettled(timeoutSec: Long): ToolResult {
    val manager = sessionManager() ?: return error("Quick Build 初始化失败（门控关闭或图形未构建）")
    val current = manager.status.value
    if (!isWork(current)) return ok(statusJson(current, "idle").toString())
    val settled =
      withTimeoutOrNull(timeoutSec * 1000L) {
        manager.status.first { status -> !isWork(status) }
      } ?: return error("等待 Quick Build 超时（${timeoutSec}s），当前：${label(manager.status.value)}")
    return ok(statusJson(settled, "done").toString())
  }

  private suspend fun stop(): ToolResult {
    val manager = sessionManager() ?: return error("Quick Build 初始化失败（门控关闭或图形未构建）")
    manager.onCancelRequested()
    delay(500)
    return ok(statusJson(manager.status.value, "stopped").toString())
  }

  private suspend fun sessionManager(): QuickBuildSessionManager? = withContext(Dispatchers.IO) { QuickBuildGraphWarmUp.INSTANCE.warmUp(appContext) }

  private fun isWork(status: QuickBuildStatus): Boolean = status is QuickBuildStatus.Provisioning || status is QuickBuildStatus.Building

  /** 是否属于这次 tap 之后已经落地的终态。 */
  private fun isSettledAfterTap(
    status: QuickBuildStatus,
    before: QuickBuildStatus,
    startGeneration: Long,
  ): Boolean =
    when (status) {
      is QuickBuildStatus.UpToDate -> status.generation != startGeneration

      is QuickBuildStatus.Failed,
      is QuickBuildStatus.NeedsFullBuild,
      is QuickBuildStatus.Reconnecting,
      -> true

      is QuickBuildStatus.Hidden -> status.lastStartFailed

      else -> before is QuickBuildStatus.Hidden && status is QuickBuildStatus.UpToDate
    }

  private fun generationOf(status: QuickBuildStatus): Long =
    when (status) {
      is QuickBuildStatus.UpToDate -> status.generation
      is QuickBuildStatus.Building -> status.runningGeneration
      is QuickBuildStatus.Failed -> status.runningGeneration
      is QuickBuildStatus.NeedsFullBuild -> status.runningGeneration
      is QuickBuildStatus.Reconnecting -> status.runningGeneration
      else -> 0L
    }

  private fun statusJson(
    status: QuickBuildStatus,
    result: String,
  ): JSONObject =
    JSONObject().apply {
      put("result", result)
      put("status", label(status))
      put("tone", status.toTone().name.lowercase())
      put("generation", generationOf(status))
      when (status) {
        is QuickBuildStatus.Hidden -> {
          put("last_start_failed", status.lastStartFailed)
        }

        is QuickBuildStatus.Provisioning -> {
          put("message", "正在构建/安装 proxy app")
        }

        is QuickBuildStatus.Building -> {
          put("running_generation", status.runningGeneration)
          put("message", "正在增量构建")
        }

        is QuickBuildStatus.UpToDate -> {
          status.buildDurationMillis?.let { put("build_duration_ms", it) }
          put("restarted", status.restarted)
          if (status.diagnostics.isNotEmpty()) {
            put("diagnostics", diagnosticsJson(status.diagnostics))
          }
        }

        is QuickBuildStatus.Failed -> {
          val failure = status.failure
          put("running_generation", status.runningGeneration)
          put("failure", failureText(failure))
          if (failure is SessionFailure.CompileError) {
            put("diagnostics", diagnosticsJson(failure.diagnostics))
          }
        }

        is QuickBuildStatus.NeedsFullBuild -> {
          put("running_generation", status.runningGeneration)
          put("reason", status.reason.name.lowercase())
          put("awaiting_retry", status.awaitingRetry)
          put("message", "本次改动需要完整 Gradle 构建；请改用 gradle_build")
        }

        is QuickBuildStatus.Reconnecting -> {
          put("running_generation", status.runningGeneration)
          put("restart_failed", status.restartFailed)
          put("message", "编译 daemon 正在重启")
        }
      }
    }

  private fun label(status: QuickBuildStatus): String =
    when (status) {
      is QuickBuildStatus.Hidden -> if (status.lastStartFailed) "failed" else "hidden"
      is QuickBuildStatus.Provisioning -> "provisioning"
      is QuickBuildStatus.Building -> "building"
      is QuickBuildStatus.UpToDate -> "up_to_date"
      is QuickBuildStatus.Failed -> "failed"
      is QuickBuildStatus.NeedsFullBuild -> "needs_full_build"
      is QuickBuildStatus.Reconnecting -> "reconnecting"
    }

  private fun failureText(failure: SessionFailure): String =
    when (failure) {
      is SessionFailure.CompileError -> {
        "编译失败：" + failure.diagnostics.take(5).joinToString("; ") { diagnosticText(it) }
      }

      is SessionFailure.DeployError -> {
        failure.message
      }

      is SessionFailure.ProxyAppCrash -> {
        "代理应用崩溃：${failure.summary}"
      }
    }

  private fun diagnosticsJson(diagnostics: List<BuildDiagnostic>): JSONArray =
    JSONArray().apply {
      diagnostics.take(10).forEach { diagnostic ->
        put(
          JSONObject()
            .put("severity", diagnostic.severity.name.lowercase())
            .put("message", diagnostic.message)
            .put("file", diagnostic.file ?: "")
            .put("line", diagnostic.line ?: 0)
            .put("column", diagnostic.column ?: 0),
        )
      }
    }

  private fun diagnosticText(diagnostic: BuildDiagnostic): String =
    buildString {
      diagnostic.file?.takeIf { it.isNotBlank() }?.let { append(it) }
      diagnostic.line?.let { append(":").append(it) }
      if (isNotEmpty()) append(": ")
      append(diagnostic.message)
    }

  private companion object {
    const val TAP_TIMEOUT_MS = 15_000L
    const val START_OBSERVE_MS = 10_000L
  }
}
