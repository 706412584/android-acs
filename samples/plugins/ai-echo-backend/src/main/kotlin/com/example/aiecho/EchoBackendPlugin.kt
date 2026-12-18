package com.example.aiecho

import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger
import org.appdevforall.codeonthego.plugins.IPlugin
import org.appdevforall.codeonthego.plugins.PluginContext
import org.appdevforall.codeonthego.plugins.ai.LlmBackendRegistration
import org.appdevforall.codeonthego.plugins.services.LlmInferenceService

/**
 * 09 阶段 4 示例：通过 LlmInferenceService 注册一个纯本地 echo 后端。
 *
 * <p>只依赖 `plugin-api` 公共面（无宿主内部类、无 Koin）。激活时用
 * [LlmBackendRegistration] 注册，后者会在 ai-core 宿主服务重启后自动重新注册；
 * 停用时注销（幂等）。
 */
class EchoBackendPlugin : IPlugin {
  private var context: PluginContext? = null
  private var registration: LlmBackendRegistration? = null

  override fun initialize(context: PluginContext): Boolean {
    this.context = context
    return true
  }

  override fun activate(): Boolean {
    val ctx = context ?: return false
    val reg =
        LlmBackendRegistration(
            context = ctx,
            preferences = { ctx.getPluginSharedPreferences("settings") },
            watchedKeys = emptySet(),
        )
    registration = reg
    val registered = reg.start(EchoBackend())
    ctx.logger.info(
        if (registered) "Echo backend registered" else "Echo backend will register when the AI router is active",
    )
    return true
  }

  override fun deactivate(): Boolean {
    registration?.stop()
    registration = null
    return true
  }

  override fun dispose() {
    deactivate()
  }

  /** 最小 [LlmInferenceService.LlmBackend] 实现：原样回显提示词。 */
  private class EchoBackend : LlmInferenceService.LlmBackend {
    private val counter = AtomicInteger(0)

    override fun getId(): String = ID

    override fun getName(): String = "Echo (Sample)"

    override fun isAvailable(): Boolean = true

    override fun generate(prompt: String, config: LlmInferenceService.LlmConfig): CompletableFuture<LlmInferenceService.LlmResponse> =
        CompletableFuture.completedFuture(reply(prompt))

    override fun generateStreaming(
        prompt: String,
        config: LlmInferenceService.LlmConfig,
        callback: LlmInferenceService.StreamCallback,
    ) {
      val response = reply(prompt)
      try {
        callback.onToken(response.text ?: "")
        callback.onComplete(response)
      } catch (t: Throwable) {
        callback.onError(t.message ?: "Echo backend failed")
      }
    }

    override fun generateWithHistory(
        history: List<LlmInferenceService.ChatMessage>,
        prompt: String,
        config: LlmInferenceService.LlmConfig,
    ): CompletableFuture<LlmInferenceService.LlmResponse> {
      // 示例：把历史条数附在回显里，演示多轮参数可用。
      return CompletableFuture.completedFuture(reply(prompt, history.size))
    }

    private fun reply(prompt: String, historySize: Int = 0): LlmInferenceService.LlmResponse {
      val text =
          if (historySize > 0) "Echo($historySize): $prompt" else "Echo: $prompt"
      val tokens = text.split(Regex("\\s+")).count { it.isNotEmpty() }
      return LlmInferenceService.LlmResponse.success(text, tokens.coerceAtLeast(1), 0)
    }

    companion object {
      const val ID = "sample.ai-echo"
    }
  }
}
