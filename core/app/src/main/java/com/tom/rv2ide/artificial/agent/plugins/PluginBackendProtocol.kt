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
package com.tom.rv2ide.artificial.agent.plugins

import com.tom.rv2ide.ai.protocol.ModelCancellationToken
import com.tom.rv2ide.ai.protocol.ModelCompletionException
import com.tom.rv2ide.ai.protocol.ModelCompletionResponse
import com.tom.rv2ide.ai.protocol.ModelConfig
import com.tom.rv2ide.ai.protocol.ModelMessage
import com.tom.rv2ide.ai.protocol.ModelProtocol
import com.tom.rv2ide.ai.protocol.ModelRequestOptions
import com.tom.rv2ide.ai.protocol.ModelStreamCallback
import com.tom.rv2ide.ai.tool.api.ToolCall
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.appdevforall.codeonthego.plugins.services.LlmInferenceService

/**
 * 把插件注册的 `LlmBackend` 适配成 ACS 的 [ModelProtocol]（09 阶段 1）。
 *
 * <p>配置标识约定：`ModelConfig.id`（或 `baseUrl`）以 `plugin:` 开头，后缀为后端 ID。
 * [PluginBackendResolver] 会把这类配置路由到这里；其余配置仍走内置协议。
 */
class PluginBackendProtocol(
    private val serviceProvider: () -> LlmInferenceService?,
) : ModelProtocol {

  override fun complete(
      config: ModelConfig,
      messages: List<ModelMessage>,
  ): ModelCompletionResponse {
    val service =
        serviceProvider() ?: throw ModelCompletionException("Plugin LLM service is not available")
    val llmConfig = PluginLlmAdapters.toLlmConfig(config)
    val prompt = lastUserPrompt(messages)
    val history = messages.dropLast(1).map(PluginLlmAdapters::toChatMessage)
    val response =
        try {
          service.generateWithHistory(history, prompt, llmConfig).get(COMPLETION_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (e: Exception) {
          throw ModelCompletionException(e.message ?: "Plugin backend failed", e)
        }
    if (!response.success) {
      throw ModelCompletionException(response.error ?: "Plugin backend failed")
    }
    return ModelCompletionResponse(response.text ?: "", "", emptyList(), 0, response.tokensGenerated)
  }

  override fun stream(
      config: ModelConfig,
      messages: List<ModelMessage>,
      callback: ModelStreamCallback,
      cancellationToken: ModelCancellationToken,
      options: ModelRequestOptions,
  ): ModelCompletionResponse {
    val service =
        serviceProvider() ?: throw ModelCompletionException("Plugin LLM service is not available")
    val llmConfig = PluginLlmAdapters.toLlmConfig(config)
    val backend =
        service.getBackend(llmConfig.backendId)
            ?: throw ModelCompletionException(
                "Plugin LLM backend '${llmConfig.backendId}' is not registered")
    if (!backend.isAvailable) {
      throw ModelCompletionException("Plugin LLM backend '${backend.getId()}' is not available")
    }

    val prompt = lastUserPrompt(messages)
    val history = messages.dropLast(1).map(PluginLlmAdapters::toChatMessage)
    val tools = options.tools.map(PluginLlmAdapters::toToolDefinition)
    val latch = CountDownLatch(1)
    val completed = AtomicReference<LlmInferenceService.LlmResponse?>()
    val errorMessage = AtomicReference<String?>()
    val toolCalls = CopyOnWriteArrayList<ToolCall>()
    val text = StringBuilder()
    val textLock = Any()

    // One callback serves every path: StreamCallback and ToolStreamCallback declare the same
    // token/completion methods, and ReasoningStreamCallback adds reasoning and tool calls on top.
    val forward =
        object : LlmInferenceService.ReasoningStreamCallback, LlmInferenceService.StreamCallback {
          override fun onToken(token: String) {
            synchronized(textLock) { text.append(token) }
            callback.onTextDelta(token)
          }

          override fun onToolCall(request: LlmInferenceService.ToolCallRequest) {
            toolCalls.add(
                ToolCall(
                    request.callId,
                    request.name,
                    PluginLlmAdapters.argumentsToJson(request.args),
                ))
          }

          override fun onReasoningDelta(delta: String) {
            callback.onReasoningDelta(delta)
          }

          override fun onComplete(response: LlmInferenceService.LlmResponse) {
            completed.set(response)
            latch.countDown()
          }

          override fun onError(error: String) {
            errorMessage.set(error)
            latch.countDown()
          }
        }

    if (cancellationToken.isCancelled) {
      throw ModelCompletionException("Plugin backend streaming cancelled")
    }
    cancellationToken.onCancel {
      runCatching {
        (backend as? LlmInferenceService.CancellableBackend)?.cancelStreaming()
            ?: service.cancelGeneration()
      }
    }

    when {
      backend is LlmInferenceService.ReasoningCapableBackend ->
          backend.generateStreamingWithReasoning(prompt, history, llmConfig, tools, forward)
      backend is LlmInferenceService.ToolCallingBackend && tools.isNotEmpty() ->
          backend.generateStreamingWithTools(prompt, history, llmConfig, tools, forward)
      backend is LlmInferenceService.HistoryCapableBackend ->
          backend.generateStreamingWithHistory(history, prompt, llmConfig, forward)
      else -> backend.generateStreaming(prompt, llmConfig, forward)
    }

    if (!latch.await(STREAM_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
      runCatching {
        (backend as? LlmInferenceService.CancellableBackend)?.cancelStreaming()
            ?: service.cancelGeneration()
      }
      throw ModelCompletionException("Plugin backend streaming timed out")
    }
    errorMessage.get()?.let { throw ModelCompletionException(it) }
    val response = completed.get()
    if (response != null && !response.success) {
      throw ModelCompletionException(response.error ?: "Plugin backend failed")
    }
    val finalText = response?.text ?: text.toString()
    return ModelCompletionResponse(
        finalText,
        "",
        toolCalls.toList(),
        0,
        response?.tokensGenerated ?: 0,
    )
  }

  override fun supportsNativeTools(model: ModelConfig): Boolean {
    val service = serviceProvider() ?: return false
    val backend =
        service.getBackend(PluginLlmAdapters.toLlmConfig(model).backendId) ?: return false
    return backend is LlmInferenceService.ToolCallingBackend
  }

  private fun lastUserPrompt(messages: List<ModelMessage>): String {
    val last =
        messages.lastOrNull { it.role.equals("user", ignoreCase = true) } ?: messages.lastOrNull()
    return last?.content ?: ""
  }

  companion object {
    private const val COMPLETION_TIMEOUT_SECONDS = 120L
    private const val STREAM_TIMEOUT_SECONDS = 120L
  }
}
