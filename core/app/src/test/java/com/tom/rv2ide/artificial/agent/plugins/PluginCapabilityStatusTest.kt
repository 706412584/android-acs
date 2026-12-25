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
import org.appdevforall.codeonthego.plugins.services.CapabilityStatus
import org.appdevforall.codeonthego.plugins.services.LlmInferenceService
import org.appdevforall.codeonthego.plugins.services.ToolSourceRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 09 阶段 3：插件后端/工具来源能力状态映射（含旧插件默认 AVAILABLE 与异常隔离）。 */
class PluginCapabilityStatusTest {

  private open class Backend(
      private val id: String,
      private val name: String = id,
      private val available: Boolean = true,
  ) : LlmInferenceService.LlmBackend {
    override fun generate(
        prompt: String,
        config: LlmInferenceService.LlmConfig,
    ): CompletableFuture<LlmInferenceService.LlmResponse> = CompletableFuture()

    override fun generateStreaming(
        prompt: String,
        config: LlmInferenceService.LlmConfig,
        callback: LlmInferenceService.StreamCallback,
    ) = Unit

    override fun generateWithHistory(
        history: List<LlmInferenceService.ChatMessage>,
        prompt: String,
        config: LlmInferenceService.LlmConfig,
    ): CompletableFuture<LlmInferenceService.LlmResponse> = CompletableFuture()

    override fun getId(): String = id

    override fun getName(): String = name

    override fun isAvailable(): Boolean = available
  }

  private class ReportingBackend(
      id: String,
      private val status: CapabilityStatus,
      private val reason: String?,
      available: Boolean = true,
  ) : Backend(id, available = available), LlmInferenceService.StatusReportingBackend {
    override fun getStatus(): CapabilityStatus = status

    override fun getStatusMessage(): String? = reason
  }

  private open class Source(
      private val providerId: String,
      private val displayName: String = providerId,
  ) : ToolSourceRegistry.ToolSource {
    override fun getDisplayName(): String = displayName

    override fun getProviderId(): String = providerId

    override fun invoke(
        invocation: ToolSourceRegistry.ToolInvocation
    ): CompletableFuture<ToolSourceRegistry.ToolOutcome> = CompletableFuture()

    override fun listTools(): List<ToolSourceRegistry.ToolSpec> = emptyList()
  }

  private class ReportingSource(
      providerId: String,
      private val status: CapabilityStatus,
      private val reason: String?,
  ) : Source(providerId), ToolSourceRegistry.StatusReportingToolSource {
    override fun getStatus(): CapabilityStatus = status

    override fun getStatusMessage(): String? = reason
  }

  @Test
  fun legacyBackendWithoutReportingIsAvailable() {
    val entry = PluginCapabilityStatus.backendEntry(Backend("legacy", "Legacy"))
    assertEquals(CapabilityStatus.AVAILABLE, entry.status)
    assertNull(entry.message)
  }

  @Test
  fun reportingBackendExposesDegradedReason() {
    val entry =
        PluginCapabilityStatus.backendEntry(
            ReportingBackend("broken", CapabilityStatus.DEGRADED, "can't reach server")
        )
    assertEquals(CapabilityStatus.DEGRADED, entry.status)
    assertEquals("can't reach server", entry.message)
  }

  @Test
  fun unavailableBackendIsDegradedWithoutCallingStatus() {
    val entry =
        PluginCapabilityStatus.backendEntry(
            ReportingBackend(
                "unconfigured",
                CapabilityStatus.AVAILABLE,
                null,
                available = false,
            )
        )
    assertEquals(CapabilityStatus.DEGRADED, entry.status)
    assertNull(entry.message)
  }

  @Test
  fun reportingToolSourceStatusAndListingAreMapped() {
    val entry =
        PluginCapabilityStatus.toolSourceEntry(
            ReportingSource("mcp", CapabilityStatus.CONNECTING, "connecting to mcp")
        )
    assertEquals(PluginCapabilityStatus.Kind.TOOL_SOURCE, entry.kind)
    assertEquals(CapabilityStatus.CONNECTING, entry.status)
    assertEquals("connecting to mcp", entry.message)
  }

  @Test
  fun entriesCombineRegisteredBackendsAndToolSources() {
    val llm = HostLlmInferenceService().apply { registerBackend(Backend("b1", "Backend One")) }
    val tools = HostToolSourceRegistry().apply { registerToolSource(Source("s1", "Source One")) }

    val entries = PluginCapabilityStatus.entries(llm, tools)

    assertEquals(listOf("b1", "s1"), entries.map { it.id })
    assertEquals(listOf("Backend One", "Source One"), entries.map { it.name })
    assertEquals(
        listOf(PluginCapabilityStatus.Kind.BACKEND, PluginCapabilityStatus.Kind.TOOL_SOURCE),
        entries.map { it.kind },
    )
  }
}
