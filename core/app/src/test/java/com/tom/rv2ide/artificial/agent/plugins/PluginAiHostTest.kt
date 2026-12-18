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
import com.tom.rv2ide.ai.protocol.ModelConfig
import com.tom.rv2ide.ai.protocol.ModelProtocolType
import com.tom.rv2ide.ai.protocol.ModelRequestOptions
import com.tom.rv2ide.ai.protocol.ModelStreamCallback
import com.tom.rv2ide.ai.protocol.UserModelMessage
import com.tom.rv2ide.ai.tool.ToolContext
import com.tom.rv2ide.ai.tool.ToolRegistry
import java.util.concurrent.CompletableFuture
import org.appdevforall.codeonthego.plugins.services.LlmInferenceService
import org.appdevforall.codeonthego.plugins.services.ToolSourceRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 要求：宿主 LLM 路由与工具来源注册表按契约分发、隔离监听器异常、命名空间化插件工具，
 * 并在来源变化时同步到 ToolRegistry（09 阶段 1/2）。
 */
class PluginAiHostTest {

  private class FakeBackend(
      private val id: String,
      private val available: Boolean = true,
      private val reply: String = "ok",
  ) : LlmInferenceService.LlmBackend {
    var cancelled = false

    override fun generate(
        prompt: String,
        config: LlmInferenceService.LlmConfig,
    ): CompletableFuture<LlmInferenceService.LlmResponse> =
        CompletableFuture.completedFuture(LlmInferenceService.LlmResponse.success("$reply:$prompt", 3, 1))

    override fun generateStreaming(
        prompt: String,
        config: LlmInferenceService.LlmConfig,
        callback: LlmInferenceService.StreamCallback,
    ) {
      callback.onToken("$reply:")
      callback.onToken(prompt)
      callback.onComplete(LlmInferenceService.LlmResponse.success("$reply:$prompt", 3, 1))
    }

    override fun generateWithHistory(
        history: List<LlmInferenceService.ChatMessage>,
        prompt: String,
        config: LlmInferenceService.LlmConfig,
    ): CompletableFuture<LlmInferenceService.LlmResponse> = generate(prompt, config)

    override fun getId(): String = id

    override fun getName(): String = id

    override fun isAvailable(): Boolean = available
  }

  private class FakeSource(
      private val providerId: String,
      private val tools: List<ToolSourceRegistry.ToolSpec>,
      private val outcome: (ToolSourceRegistry.ToolInvocation) -> ToolSourceRegistry.ToolOutcome,
  ) : ToolSourceRegistry.ToolSource {
    var cancelledCallId: String? = null

    override fun getDisplayName(): String = providerId

    override fun getProviderId(): String = providerId

    override fun listTools(): List<ToolSourceRegistry.ToolSpec> = tools

    override fun invoke(
        invocation: ToolSourceRegistry.ToolInvocation
    ): CompletableFuture<ToolSourceRegistry.ToolOutcome> =
        CompletableFuture.completedFuture(outcome(invocation))

    override fun cancel(callId: String) {
      cancelledCallId = callId
    }
  }

  private class FakeSpec(
      private val name: String,
      private val readOnly: Boolean = false,
      private val approval: Boolean = true,
  ) : ToolSourceRegistry.ToolSpec {
    override fun getDescription(): String = "desc-$name"

    override fun getName(): String = name

    override fun getParametersSchema(): Map<String, Any> =
        mapOf("type" to "object", "properties" to mapOf("q" to mapOf("type" to "string")))

    override fun isReadOnly(): Boolean = readOnly

    override fun requiresApproval(): Boolean = approval
  }

  private fun config(backendId: String): LlmInferenceService.LlmConfig =
      LlmInferenceService.LlmConfig(backendId).apply { modelName = "m" }

  @Test
  fun hostLlmServiceRoutesToRegisteredBackend() {
    val service = HostLlmInferenceService()
    val backend = FakeBackend("echo")
    service.registerBackend(backend)

    assertTrue(service.isBackendAvailable("echo"))
    assertEquals("echo", service.getAvailableBackends().single().getId())
    val response = service.generateCompletion("hi", config("echo")).get()
    assertTrue(response.success)
    assertEquals("ok:hi", response.text)
  }

  @Test
  fun hostLlmServiceFailsWhenBackendMissingOrUnavailable() {
    val service = HostLlmInferenceService()
    val missing = service.generateCompletion("hi", config("nope")).get()
    assertFalse(missing.success)
    assertEquals(LlmInferenceService.FailureKind.CONFIGURATION, missing.failureKind)

    service.registerBackend(FakeBackend("off", available = false))
    assertFalse(service.isBackendAvailable("off"))
    val unavailable = service.generateCompletion("hi", config("off")).get()
    assertFalse(unavailable.success)
  }

  @Test
  fun hostLlmServiceNotifiesListenersAndIsolatesExceptions() {
    val service = HostLlmInferenceService()
    val seen = mutableListOf<String>()
    service.addBackendChangeListener { error("listener boom") }
    service.addBackendChangeListener { seen.add(it) }

    service.registerBackend(FakeBackend("a"))
    service.unregisterBackend("a")

    assertEquals(listOf("a", "a"), seen)
  }

  @Test
  fun hostToolRegistryReplacesByProviderAndUnregistersByIdentity() {
    val registry = HostToolSourceRegistry()
    val first = FakeSource("p1", listOf(FakeSpec("t1"))) {
      object : ToolSourceRegistry.ToolOutcome {
        override fun getOutput() = "one"
        override fun isSuccess() = true
      }
    }
    val replacement = FakeSource("p1", listOf(FakeSpec("t2"))) {
      object : ToolSourceRegistry.ToolOutcome {
        override fun getOutput() = "two"
        override fun isSuccess() = true
      }
    }
    val changes = mutableListOf<String>()
    registry.addToolSourceListener { changes.add(it) }

    registry.registerToolSource(first)
    registry.registerToolSource(replacement)
    assertEquals(1, registry.getToolSources().size)
    assertEquals("t2", registry.getToolSources().single().listTools().single().getName())

    // 旧实例已被替换，按实例注销不生效。
    registry.unregisterToolSource(first)
    assertEquals(1, registry.getToolSources().size)
    registry.unregisterToolSource(replacement)
    assertTrue(registry.getToolSources().isEmpty())
    assertEquals(3, changes.size)
  }

  @Test
  fun pluginToolBridgeNamespacesAndCleansUpTools() {
    val tools = ToolRegistry()
    val sources = HostToolSourceRegistry()
    val bridge = PluginToolBridge(tools, sources)
    val source = FakeSource("com.example", listOf(FakeSpec("echo", readOnly = true, approval = false))) {
      object : ToolSourceRegistry.ToolOutcome {
        override fun getOutput() = "ok"
        override fun isSuccess() = true
      }
    }

    sources.registerToolSource(source)
    val adapter = bridge.adapterFor("plugin__com.example__echo")
    assertNotNull(adapter)
    assertNotNull(tools.get("plugin__com.example__echo"))
    assertTrue(adapter!!.isConcurrencySafe())
    assertFalse(adapter.needsConfirmation())

    sources.unregisterToolSource(source)
    assertNull(bridge.adapterFor("plugin__com.example__echo"))
    assertNull(tools.get("plugin__com.example__echo"))
  }

  @Test
  fun pluginToolAdapterExecutesAndMapsFailure() {
    val source = FakeSource("p", listOf(FakeSpec("boom", approval = true))) { invocation ->
      object : ToolSourceRegistry.ToolOutcome {
        override fun getOutput() = "out:${invocation.getToolName()}:${invocation.getArguments()["q"]}"
        override fun isSuccess() = false
        override fun getErrorMessage() = "bad input"
      }
    }
    val adapter = PluginToolSourceAdapter(source, source.listTools().single())
    val context = ToolContext.Builder().homePath("/tmp").toolCallId("call-1").build()

    val result = adapter.execute(JSONObject().put("q", "x"), context)

    assertTrue(result.isError)
    assertTrue(result.content.contains("bad input"))
    assertTrue(result.content.contains("out:boom:x"))
  }

  @Test
  fun pluginLlmAdaptersConvertConfigAndMessages() {
    val pluginConfig =
        ModelConfig.builder(
                "plugin:echo",
                "Echo",
                ModelProtocolType.OPENAI_COMPATIBLE,
                "Echo",
                "plugin://echo",
                "",
                "echo-1",
            )
            .build()

    assertTrue(PluginLlmAdapters.isPluginConfig(pluginConfig))
    assertEquals("echo", PluginLlmAdapters.backendIdOf(pluginConfig))
    val llm = PluginLlmAdapters.toLlmConfig(pluginConfig)
    assertEquals("echo", llm.backendId)
    assertEquals("echo-1", llm.modelName)

    val msg = PluginLlmAdapters.toChatMessage(UserModelMessage("hello"))
    assertEquals(LlmInferenceService.ChatMessage.Role.USER, msg.role)
    assertEquals("hello", msg.content)
  }

  private fun pluginConfig(id: String): ModelConfig =
      ModelConfig.builder(
              "plugin:$id",
              id,
              ModelProtocolType.OPENAI_COMPATIBLE,
              id,
              "plugin://$id",
              "",
              "$id-1",
          )
          .build()

  @Test
  fun pluginBackendProtocolRoutesReasoningCapableBackendsAndForwardsDeltas() {
    val service = HostLlmInferenceService()
    val seenHistory = mutableListOf<LlmInferenceService.ChatMessage>()
    val seenTools = mutableListOf<LlmInferenceService.ToolDefinition>()
    val backend =
        object : LlmInferenceService.ReasoningCapableBackend {
          override fun generate(
              prompt: String,
              config: LlmInferenceService.LlmConfig,
          ): CompletableFuture<LlmInferenceService.LlmResponse> =
              CompletableFuture.completedFuture(LlmInferenceService.LlmResponse.success("ok", 1, 1))

          override fun generateStreaming(
              prompt: String,
              config: LlmInferenceService.LlmConfig,
              callback: LlmInferenceService.StreamCallback,
          ) = error("plain streaming path should not be used for a reasoning backend")

          override fun generateWithHistory(
              history: List<LlmInferenceService.ChatMessage>,
              prompt: String,
              config: LlmInferenceService.LlmConfig,
          ): CompletableFuture<LlmInferenceService.LlmResponse> = generate(prompt, config)

          override fun generateStreamingWithReasoning(
              prompt: String,
              history: List<LlmInferenceService.ChatMessage>,
              config: LlmInferenceService.LlmConfig,
              tools: List<LlmInferenceService.ToolDefinition>,
              callback: LlmInferenceService.ReasoningStreamCallback,
          ) {
            seenHistory += history
            seenTools += tools
            callback.onReasoningDelta("think ")
            callback.onReasoningDelta("harder")
            callback.onToken("answer")
            callback.onComplete(LlmInferenceService.LlmResponse.success("answer", 4, 10))
          }

          override fun getId(): String = "reasoner"

          override fun getName(): String = "reasoner"

          override fun isAvailable(): Boolean = true
        }
    service.registerBackend(backend)

    val protocols = PluginBackendProtocol { service }
    val reasoning = mutableListOf<String>()
    val text = mutableListOf<String>()
    val response =
        protocols.stream(
            pluginConfig("reasoner"),
            listOf(UserModelMessage("earlier"), UserModelMessage("now")),
            object : ModelStreamCallback {
              override fun onTextDelta(delta: String) {
                text += delta
              }

              override fun onReasoningDelta(delta: String) {
                reasoning += delta
              }
            },
            ModelCancellationToken(),
            ModelRequestOptions.defaults(),
        )

    assertEquals("answer", response.text)
    assertEquals(listOf("think ", "harder"), reasoning)
    assertEquals(listOf("answer"), text)
    assertEquals(listOf("earlier"), seenHistory.map { it.content })
    assertTrue(seenTools.isEmpty())
  }

  @Test
  fun pluginBackendProtocolUsesHistoryCapableBackendWhenNoTools() {
    val service = HostLlmInferenceService()
    val seenHistory = mutableListOf<LlmInferenceService.ChatMessage>()
    val backend =
        object : LlmInferenceService.HistoryCapableBackend {
          override fun generate(
              prompt: String,
              config: LlmInferenceService.LlmConfig,
          ): CompletableFuture<LlmInferenceService.LlmResponse> =
              CompletableFuture.completedFuture(LlmInferenceService.LlmResponse.success("ok", 1, 1))

          override fun generateStreaming(
              prompt: String,
              config: LlmInferenceService.LlmConfig,
              callback: LlmInferenceService.StreamCallback,
          ) = error("plain streaming path should not be used for a history backend")

          override fun generateWithHistory(
              history: List<LlmInferenceService.ChatMessage>,
              prompt: String,
              config: LlmInferenceService.LlmConfig,
          ): CompletableFuture<LlmInferenceService.LlmResponse> = generate(prompt, config)

          override fun generateStreamingWithHistory(
              history: List<LlmInferenceService.ChatMessage>,
              prompt: String,
              config: LlmInferenceService.LlmConfig,
              callback: LlmInferenceService.StreamCallback,
          ) {
            seenHistory += history
            callback.onToken(prompt)
            callback.onComplete(LlmInferenceService.LlmResponse.success(prompt, 1, 1))
          }

          override fun getId(): String = "hist"

          override fun getName(): String = "hist"

          override fun isAvailable(): Boolean = true
        }
    service.registerBackend(backend)

    val protocol = PluginBackendProtocol { service }
    val response =
        protocol.stream(
            pluginConfig("hist"),
            listOf(UserModelMessage("first"), UserModelMessage("second")),
            object : ModelStreamCallback {
              override fun onTextDelta(delta: String) = Unit

              override fun onReasoningDelta(delta: String) = Unit
            },
            ModelCancellationToken(),
            ModelRequestOptions.defaults(),
        )

    assertEquals("second", response.text)
    assertEquals(listOf("first"), seenHistory.map { it.content })
  }

  @Test
  fun pluginBackendProtocolFailsWhenStreamCompletesWithFailureResponse() {
    val service = HostLlmInferenceService()
    val backend =
        object : LlmInferenceService.LlmBackend {
          override fun generate(
              prompt: String,
              config: LlmInferenceService.LlmConfig,
          ): CompletableFuture<LlmInferenceService.LlmResponse> =
              CompletableFuture.completedFuture(LlmInferenceService.LlmResponse.success("ok", 1, 1))

          override fun generateStreaming(
              prompt: String,
              config: LlmInferenceService.LlmConfig,
              callback: LlmInferenceService.StreamCallback,
          ) {
            callback.onComplete(LlmInferenceService.LlmResponse.failure("denied"))
          }

          override fun generateWithHistory(
              history: List<LlmInferenceService.ChatMessage>,
              prompt: String,
              config: LlmInferenceService.LlmConfig,
          ): CompletableFuture<LlmInferenceService.LlmResponse> = generate(prompt, config)

          override fun getId(): String = "failing"

          override fun getName(): String = "failing"

          override fun isAvailable(): Boolean = true
        }
    service.registerBackend(backend)
    val protocol = PluginBackendProtocol { service }

    val failure =
        assertThrows(ModelCompletionException::class.java) {
          protocol.stream(
              pluginConfig("failing"),
              listOf(UserModelMessage("hi")),
              object : ModelStreamCallback {
                override fun onTextDelta(delta: String) = Unit

                override fun onReasoningDelta(delta: String) = Unit
              },
              ModelCancellationToken(),
              ModelRequestOptions.defaults(),
          )
        }

    assertEquals("denied", failure.message)
  }

  @Test
  fun pluginBackendProtocolDoesNotDispatchWhenTokenAlreadyCancelled() {
    val service = HostLlmInferenceService()
    var started = false
    val backend =
        object : LlmInferenceService.LlmBackend {
          override fun generate(
              prompt: String,
              config: LlmInferenceService.LlmConfig,
          ): CompletableFuture<LlmInferenceService.LlmResponse> =
              CompletableFuture.completedFuture(LlmInferenceService.LlmResponse.success("ok", 1, 1))

          override fun generateStreaming(
              prompt: String,
              config: LlmInferenceService.LlmConfig,
              callback: LlmInferenceService.StreamCallback,
          ) {
            started = true
          }

          override fun generateWithHistory(
              history: List<LlmInferenceService.ChatMessage>,
              prompt: String,
              config: LlmInferenceService.LlmConfig,
          ): CompletableFuture<LlmInferenceService.LlmResponse> = generate(prompt, config)

          override fun getId(): String = "cancelled"

          override fun getName(): String = "cancelled"

          override fun isAvailable(): Boolean = true
        }
    service.registerBackend(backend)
    val protocol = PluginBackendProtocol { service }
    val token = ModelCancellationToken().apply { cancel() }

    assertThrows(ModelCompletionException::class.java) {
      protocol.stream(
          pluginConfig("cancelled"),
          listOf(UserModelMessage("hi")),
          object : ModelStreamCallback {
            override fun onTextDelta(delta: String) = Unit

            override fun onReasoningDelta(delta: String) = Unit
          },
          token,
          ModelRequestOptions.defaults(),
      )
    }

    assertFalse("cancelled token should prevent dispatching the backend", started)
  }
}
