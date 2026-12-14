package com.tom.rv2ide.services.localmodel

import com.tom.rv2ide.artificial.agent.AssistantModelPicker
import com.tom.rv2ide.artificial.agent.AssistantModelPicker.Choice
import com.tom.rv2ide.artificial.agent.localmodel.LocalModelSelection
import com.tom.rv2ide.artificial.agent.manage.ManageProviderItem
import com.tom.rv2ide.services.localmodel.assets.LocalModelAsset
import com.tom.rv2ide.services.localmodel.contract.LocalModelRunTarget
import java.net.URI
import com.tom.rv2ide.services.localmodel.contract.LocalModelEndpoint
import com.tom.rv2ide.services.localmodel.contract.LocalModelTarget
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalModelSelectionTest {
  @get:Rule val temporary = TemporaryFolder()
  private val target = LocalModelTarget("fixture", "a".repeat(64), "acs-fixture", 4096)

  private val local = LocalModelEndpoint.PROVIDER_ID
  private val asset = LocalModelAsset(target, "fixture", "0.6B", "test", "", 12L, 114688L,
      experimental = false, allowReadTool = false,
      hf = URI("https://huggingface.co/fixed"), modelScope = URI("https://modelscope.cn/fixed"))

  @Test fun localProviderIsFixedEvenWithoutRecordsOrRuntime() {
    val entries = AssistantModelPicker.entries(emptyList(), "deepseek", "cloud", null,
        "本地模型", listOf(asset), null, null) { false }
    assertEquals(local, entries.single().id)
    assertTrue(entries.single().models.isEmpty())
    assertTrue(ManageProviderItem.draft(label = " localllm ").conflictsWithLocalProvider("本地模型"))
    assertTrue(ManageProviderItem.draft(label = "本地模型").conflictsWithLocalProvider("Local models"))
    assertFalse(ManageProviderItem.draft(label = "other").conflictsWithLocalProvider("本地模型"))
  }

  @Test fun oneProviderSeparatesSameNamedDeviceAndExternalChoices() {
    val record = ManageProviderItem.draft(id = local, label = "old", baseUrl = "http://localhost:1234/v1",
        slots = listOf("fixture[4k]", "fixture", "other", "")).toConfig()
    val run = LocalModelRunTarget(target, "generation")
    fun choices(managed: LocalModelSelection.Managed?) = AssistantModelPicker.entries(
        listOf(record, record), local, "fixture", "unused", "本地模型", listOf(asset), managed, run) { true }.single()
    val device = choices(LocalModelSelection.Managed(target))
    assertEquals("本地模型", device.label)
    assertEquals(listOf(Choice.Device("fixture", true, run), Choice.External("fixture", false),
        Choice.External("other", false)), device.models)
    assertEquals(Choice.External("fixture", true), choices(null).models.single { it.selected })
    assertFalse(choices(LocalModelSelection.Managed(null)).models.any { it.selected })
  }

  @Test fun stoppedSelectionAndLegacyPreferencesDoNotRequireAProviderRecord() {
    val entries = AssistantModelPicker.entries(emptyList(), "custom", "mock", "legacy[8k]",
        "本地模型", listOf(asset), LocalModelSelection.Managed(target), null) { true }
    assertEquals(listOf(local, "custom"), entries.map { it.id })
    assertEquals(listOf(Choice.Device("fixture", true, null), Choice.External("legacy", false)), entries.first().models)
    assertEquals(Choice.External("mock", false), entries.last().models.single())
  }

  @Test fun experimentalModelIsSelectableOnlyWhenReadyAndKeepsItsIdentityAfterStop() {
    val experimental = asset.copy(experimental = true)
    val run = LocalModelRunTarget(target, "experimental-run")
    fun choices(ready: LocalModelRunTarget?, selected: LocalModelSelection.Managed?) =
        AssistantModelPicker.entries(emptyList(), "deepseek", "cloud", null, "本地模型",
            listOf(experimental), selected, ready) { false }.single().models
    assertTrue(choices(null, null).isEmpty())
    assertEquals(listOf(Choice.Device(asset.name, false, run)), choices(run, null))
    assertEquals(listOf(Choice.Device(asset.name, true, null)), choices(null, LocalModelSelection.Managed(target)))
    assertTrue(choices(run.copy(model = target.copy(sha256 = "b".repeat(64))), null).isEmpty())
  }

  @Test fun connectionDraftPreservesRecordAndRespectsUrlPriority() {
    val old = ManageProviderItem.localDraft(null, "http://localhost:1234", "legacy")
    assertEquals("http://localhost:1234", old.baseUrl)
    assertEquals("legacy", old.mainModel)
    assertFalse(old.needsLocalRecord())
    val advanced = old.copy(baseUrl = "http://localhost:1234/path/v1", userAgent = "client",
        slots = listOf("main[8k]", "other", "", ""))
    assertTrue(advanced.needsLocalRecord())
    assertEquals(advanced, ManageProviderItem.localDraft(advanced.toConfig(), old.baseUrl, old.mainModel))
    assertTrue(ManageProviderItem.validLocalUrl(old.baseUrl))
    assertTrue(ManageProviderItem.validLocalUrl(advanced.baseUrl))
    assertFalse(ManageProviderItem.validLocalUrl("httpnot-an-address"))
    assertFalse(ManageProviderItem.validLocalUrl("http://localhost:99999/v1"))
  }

  @Test fun selectionIsAtomicAndContainsNoRuntimeCredential() {
    val file = File(temporary.root, "selection.json")
    val selection = LocalModelSelection(file)
    assertNull(selection.managed)
    assertTrue(selection.save(target))
    assertEquals(target, selection.managed?.model)
    assertEquals(target, LocalModelSelection(file).managed?.model)
    val json = org.json.JSONObject(file.readText())
    assertEquals(setOf("version", "endpoint", "id", "sha256", "alias", "context"), json.keys().asSequence().toSet())
    assertEquals(LocalModelEndpoint.BASE_URL, json.getString("endpoint"))
    assertTrue(selection.useExternal())
    assertNull(selection.managed)
    assertFalse(file.exists())
    assertTrue(selection.useExternal())
  }

  @Test fun failedExternalSelectionKeepsManagedChoiceAcrossRestart() {
    val file = File(temporary.root, "selection.json")
    val selection = LocalModelSelection(file)
    assertTrue(selection.save(target))
    assertFalse(selection.useExternal { false })
    assertEquals(target, LocalModelSelection(file).managed?.model)
    assertFalse(selection.useExternal { error("外接配置未能保存") })
    assertEquals(target, selection.managed?.model)
    assertEquals(target, LocalModelSelection(file).managed?.model)
  }

  @Test fun damagedSelectionNeverBecomesExternal() {
    val file = File(temporary.root, "selection.json")
    for (body in listOf("{", "{}", "x".repeat(4097))) {
      file.writeText(body)
      val selection = LocalModelSelection(file)
      assertNotNull(selection.managed)
      assertNull(selection.managed?.model)
      assertTrue(selection.useExternal())
      assertNull(selection.managed)
    }
    assertTrue(LocalModelSelection(file).save(target))
    val json = org.json.JSONObject(file.readText()).put("endpoint", "https://example.org/v1")
    file.writeText(json.toString())
    assertNotNull(LocalModelSelection(file).managed)
    assertNull(LocalModelSelection(file).managed?.model)
  }

  @Test fun failedWriteDoesNotReplacePreviousSelection() {
    val parent = File(temporary.root, "models").apply { mkdir() }
    val file = File(parent, "selection.json")
    val selection = LocalModelSelection(file)
    assertTrue(selection.save(target))
    assertTrue(file.delete())
    assertTrue(parent.delete())
    parent.writeText("阻止创建目录")
    assertFalse(selection.save(target.copy(id = "other")))
    assertEquals(target, selection.managed?.model)
  }

  @Test fun loopbackPortConflictDoesNotRecognizeRemoteProvidersAsManaged() {
    assertTrue(LocalModelEndpoint.conflictsWithListener("http://127.0.0.1:38080/v1"))
    assertTrue(LocalModelEndpoint.conflictsWithListener("http://localhost:38080/v1"))
    assertFalse(LocalModelEndpoint.conflictsWithListener("http://127.0.0.1:11434/v1"))
    assertFalse(LocalModelEndpoint.conflictsWithListener("http://192.168.1.2:38080/v1"))
    assertFalse(LocalModelEndpoint.conflictsWithListener("http://127.0.0.1.evil.example:38080/v1"))
    assertFalse(LocalModelEndpoint.conflictsWithListener(null))
  }
}
