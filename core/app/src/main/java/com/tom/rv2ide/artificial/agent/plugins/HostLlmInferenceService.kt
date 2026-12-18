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

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import org.appdevforall.codeonthego.plugins.services.LlmInferenceService

/**
 * 宿主侧 [LlmInferenceService] 实现（09 阶段 1）。
 *
 * <p>ACS 的 Agent 内建，因此由宿主提供路由角色：插件后端在 `activate()` 里调用
 * `registerBackend`，宿主把每次生成请求按 `LlmConfig.backendId` 路由到对应后端；
 * 监听器在注册/注销/状态变化时收到通知（异常隔离，不影响其它监听器）。
 */
class HostLlmInferenceService : LlmInferenceService {

  private val backends = ConcurrentHashMap<String, LlmInferenceService.LlmBackend>()
  private val listeners = CopyOnWriteArrayList<LlmInferenceService.BackendChangeListener>()

  @Volatile private var selectedBackendId: String? = null

  override fun addBackendChangeListener(listener: LlmInferenceService.BackendChangeListener) {
    listeners.addIfAbsent(listener)
  }

  override fun removeBackendChangeListener(listener: LlmInferenceService.BackendChangeListener) {
    listeners.remove(listener)
  }

  override fun registerBackend(backend: LlmInferenceService.LlmBackend) {
    backends[backend.getId()] = backend
    notifyBackendChanged(backend.getId())
  }

  override fun unregisterBackend(backendId: String) {
    if (backends.remove(backendId) != null) {
      notifyListeners(backendId)
    }
  }

  override fun getAvailableBackends(): List<LlmInferenceService.LlmBackend> = backends.values.toList()

  override fun getBackend(backendId: String): LlmInferenceService.LlmBackend? = backends[backendId]

  override fun isBackendAvailable(backendId: String): Boolean = backends[backendId]?.isAvailable == true

  override fun getPreferredBackendId(): String? = selectedBackendId

  /** 宿主选择器更新首选后端时调用。 */
  fun setPreferredBackendId(backendId: String?) {
    selectedBackendId = backendId
    if (backendId != null) notifyBackendChanged(backendId)
  }

  override fun notifyBackendChanged(backendId: String) {
    if (!backends.containsKey(backendId)) return
    notifyListeners(backendId)
  }

  private fun notifyListeners(backendId: String) {
    listeners.forEach { listener -> runCatching { listener.onBackendChanged(backendId) } }
  }

  override fun generateCompletion(
      prompt: String,
      config: LlmInferenceService.LlmConfig,
  ): CompletableFuture<LlmInferenceService.LlmResponse> =
      backendFor(config)?.generate(prompt, config) ?: failedMissing(config)

  override fun generateStreaming(
      prompt: String,
      config: LlmInferenceService.LlmConfig,
      callback: LlmInferenceService.StreamCallback,
  ) {
    val backend = backendFor(config)
    if (backend == null) {
      callback.onError("No LLM backend registered for '${config.backendId}'")
      return
    }
    backend.generateStreaming(prompt, config, callback)
  }

  override fun generateStreamingWithTools(
      prompt: String,
      history: List<LlmInferenceService.ChatMessage>,
      config: LlmInferenceService.LlmConfig,
      tools: List<LlmInferenceService.ToolDefinition>,
      callback: LlmInferenceService.ToolStreamCallback,
  ) {
    val backend = backendFor(config)
    if (backend is LlmInferenceService.ToolCallingBackend) {
      backend.generateStreamingWithTools(prompt, history, config, tools, callback)
    } else {
      callback.onError("Backend '${config.backendId}' does not support native tool calling")
    }
  }

  override fun generateWithHistory(
      history: List<LlmInferenceService.ChatMessage>,
      prompt: String,
      config: LlmInferenceService.LlmConfig,
  ): CompletableFuture<LlmInferenceService.LlmResponse> =
      backendFor(config)?.generateWithHistory(history, prompt, config) ?: failedMissing(config)

  override fun getEmbeddings(text: String, backendId: String): CompletableFuture<FloatArray> {
    val backend = backends[backendId] as? LlmInferenceService.EmbeddingBackend
        ?: return CompletableFuture<FloatArray>().apply {
          completeExceptionally(IllegalStateException("No embedding backend registered for '$backendId'"))
        }
    return backend.embed(listOf(text)).thenApply { vectors ->
      vectors.firstOrNull() ?: throw IllegalStateException("Embedding backend returned no vectors")
    }
  }

  override fun cancelGeneration() {
    backends.values.forEach { backend ->
      (backend as? LlmInferenceService.CancellableBackend)?.let { runCatching { it.cancelStreaming() } }
    }
  }

  private fun backendFor(config: LlmInferenceService.LlmConfig): LlmInferenceService.LlmBackend? =
      backends[config.backendId]?.takeIf { it.isAvailable }

  private fun failedMissing(
      config: LlmInferenceService.LlmConfig,
  ): CompletableFuture<LlmInferenceService.LlmResponse> =
      CompletableFuture.completedFuture(
          LlmInferenceService.LlmResponse.failure(
              "No available LLM backend registered for '${config.backendId}'",
              LlmInferenceService.FailureKind.CONFIGURATION,
          ))
}
