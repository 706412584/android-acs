/*
 * This file is part of AndroidCodeStudio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.artificial.agent

import android.content.Context
import androidx.preference.PreferenceManager
import com.tom.rv2ide.R
import com.tom.rv2ide.artificial.agent.localmodel.LocalModelSelection
import com.tom.rv2ide.artificial.agent.manage.AssistantManageActivity
import com.tom.rv2ide.artificial.agent.manage.ManageChangeSignal
import com.tom.rv2ide.artificial.agent.manage.ManageProviderItem
import com.tom.rv2ide.artificial.agents.Agents
import com.tom.rv2ide.artificial.secrets.ApiKey
import com.tom.rv2ide.resources.R.string
import com.tom.rv2ide.services.localmodel.LocalModelManager
import com.tom.rv2ide.services.localmodel.assets.LocalModelAsset
import com.tom.rv2ide.services.localmodel.contract.LocalModelEndpoint.PROVIDER_ID
import com.tom.rv2ide.services.localmodel.contract.LocalModelRunTarget

/** 对话顶栏和助手设置使用同一个选模页。安装和连接表单不属于选模流程。 */
object AssistantModelPicker {
  fun open(context: Context) = AssistantManageActivity.start(context, AssistantManageActivity.SECTION_MODEL_PICKER)

  internal data class ProviderEntry(val id: String, val label: String, val models: List<Choice>)

  // 同一服务商下，本机与外接模型即使同名也不能共享选择身份。
  internal sealed interface Choice {
    val name: String
    val selected: Boolean
    data class External(override val name: String, override val selected: Boolean) : Choice
    data class Device(override val name: String, override val selected: Boolean,
        val ready: LocalModelRunTarget?) : Choice
  }

  internal fun configuredProviderEntries(context: Context): List<ProviderEntry> {
    val manager = LocalModelManager.get(context)
    val agents = Agents(context)
    val provider = agents.getProvider()
    val selected = LocalModelSelection.get(context).managed
    val records = ProviderConfigStore(context).load()
    val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    val stored = prefs.getString(ManageProviderItem.LOCAL_MODEL_KEY, null)
    val ready = manager.status.value.runTarget?.let { manager.readyTarget(it.model) }
    return entries(records, provider, externalModelLabel(context, agents, provider), stored,
        context.getString(R.string.acs_local_model), manager.catalog.models, selected, ready) { id ->
      AgentModelConfigs.isProviderUsable(id, AgentOrchestrator.customBaseUrlFor(context, id))
    }
  }

  internal fun entries(
      records: List<ProviderConfig>, currentProvider: String, currentModel: String, storedLocalModel: String?,
      localLabel: String, catalog: List<LocalModelAsset>, selected: LocalModelSelection.Managed?,
      ready: LocalModelRunTarget?, usable: (String) -> Boolean,
  ): List<ProviderEntry> {
    // 与 ProviderConfigStore.find 一致：重复 id 只展示、使用首条记录。
    val byId = linkedMapOf<String, ProviderConfig>()
    records.forEach { byId.putIfAbsent(it.id, it) }
    val result = mutableListOf<ProviderEntry>()
    // 固定分组不落盘。没有记录时也不把预设示例当成已连接的服务。
    for (id in (listOf(PROVIDER_ID) + byId.keys + currentProvider).distinct()) {
      val local = id == PROVIDER_ID
      val record = byId[id]
      val models = mutableListOf<Choice>()
      if (local) {
        for (asset in catalog) {
          val current = asset.target == selected?.model
          val session = ready?.takeIf { it.model == asset.target }
          if (current || session != null) models.add(Choice.Device(asset.name, current, session))
        }
      }
      val externalUsable = usable(id)
      if (!local && !externalUsable) continue
      if (externalUsable) {
        val names = linkedSetOf<String>()
        if (record != null) ProviderConfig.SLOT_ORDER.mapTo(names) { record.apiModelId(it) }
        if (local && record?.mainModel.isNullOrBlank()) names.add(ContextSizeParser.stripSuffix(storedLocalModel))
        val active = ContextSizeParser.stripSuffix(currentModel)
        if (id == currentProvider) names.add(active)
        names.filter { it.isNotBlank() }.forEach { name ->
          models.add(Choice.External(name, selected == null && id == currentProvider && name == active))
        }
      }
      val label = if (local) localLabel else record?.label ?: ProviderPresets.labelFor(id)
      result.add(ProviderEntry(id, label, models))
    }
    return result
  }

  /** 只接受列表展示时的就绪代次；过期时不回退到同名外接模型。 */
  internal fun select(context: Context, providerId: String, choice: Choice): Int? = when (choice) {
    is Choice.Device -> {
      val target = choice.ready
      if (providerId == PROVIDER_ID && target != null &&
          LocalModelSelection.get(context).useForChat(LocalModelManager.get(context), target)) null
      else R.string.acs_local_run_expired
    }
    is Choice.External -> selectExternalModel(context, providerId, choice.name)
  }

  internal fun restoreExternal(context: Context): Int? =
      selectExternalModel(context, Agents(context).getProvider(), null)

  internal fun selectExternalModel(context: Context, providerId: String, model: String?,
      editCustom: Boolean = false): Int? {
    val endpoint = AgentModelConfigs.endpointFor(providerId, AgentOrchestrator.customBaseUrlFor(context, providerId))
    if (LocalModelManager.get(context).blocksExternal(endpoint?.baseUrl)) return R.string.acs_local_port_reserved
    val saved = LocalModelSelection.get(context).useExternal {
      if (model == null) return@useExternal true
      if (editCustom) ApiKey.setCustomModel(model)
      Agents(context).selectModel(providerId, model)
    }
    if (!saved) return R.string.acs_local_selection_write_failed
    ManageChangeSignal.markChanged()
    ProviderConfigStore.notifyChanged()
    return null
  }

  private fun externalModelLabel(context: Context, agents: Agents, provider: String): String =
      if (provider == PROVIDER_ID) AgentModelConfigs.externalModelId(context, agents, provider, ProviderConfig.SLOT_MAIN)
      else agents.getAgent()

  fun summaryLabel(context: Context): String {
    val selection = LocalModelSelection.get(context)
    if (selection.managed != null) {
      val asset = selection.selectedAsset(LocalModelManager.get(context))
      return asset?.let { context.getString(R.string.acs_local_managed_label, it.name) }
          ?: context.getString(R.string.acs_local_selection_invalid)
    }
    val agents = Agents(context)
    val provider = agents.getProvider()
    val model = externalModelLabel(context, agents, provider)
    if (provider == PROVIDER_ID) return context.getString(R.string.acs_local_external_label, model)
    return context.getString(string.ai_assistant_model_summary, ProviderPresets.labelFor(provider), model)
  }
}
