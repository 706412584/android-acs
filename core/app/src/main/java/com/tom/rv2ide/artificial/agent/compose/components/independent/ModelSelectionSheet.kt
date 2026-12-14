/*
 * This file is part of AndroidCodeStudio.
 *
 * Adapted from Aharou (https://github.com/520huxiangli/Aharou),
 * licensed under the GNU General Public License v3.0 or later.
 * Modifications for AndroidCodeStudio are licensed under the same terms.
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

package com.tom.rv2ide.artificial.agent.compose.components.independent

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.tom.rv2ide.R as AppR
import com.tom.rv2ide.artificial.agent.AssistantModelPicker
import com.tom.rv2ide.artificial.agent.AssistantModelPicker.Choice
import com.tom.rv2ide.artificial.agent.AssistantModelPicker.ProviderEntry
import com.tom.rv2ide.artificial.agent.compose.compat.AppTextField
import com.tom.rv2ide.artificial.agent.compose.compat.ChevronRotationStyle
import com.tom.rv2ide.artificial.agent.compose.compat.ExpandableChevronIcon
import com.tom.rv2ide.artificial.agent.compose.theme.Spacing
import com.tom.rv2ide.artificial.agent.compose.theme.semanticColors
import com.tom.rv2ide.artificial.agent.localmodel.LocalModelSelection
import com.tom.rv2ide.artificial.agent.manage.AssistantManageActivity
import com.tom.rv2ide.artificial.agent.manage.ManageBottomBar
import com.tom.rv2ide.artificial.agent.manage.ManagePage
import com.tom.rv2ide.artificial.agent.manage.ideThemeColor
import com.tom.rv2ide.artificial.secrets.ApiKey
import com.tom.rv2ide.resources.R
import com.tom.rv2ide.services.localmodel.LocalModelManager
import com.tom.rv2ide.services.localmodel.contract.LocalModelEndpoint.PROVIDER_ID
import compose.icons.FeatherIcons
import compose.icons.feathericons.Check
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 保留原选择器的分组折叠偏好；搜索时临时展开，不改偏好。 */
class ModelSheetCollapseStore(context: Context) {
    private val prefs = context.getSharedPreferences("ai_agent_tools", Context.MODE_PRIVATE)

    fun collapsedProviderIds(): Set<String> =
        prefs.getStringSet(COLLAPSED_IDS_KEY, null)?.toSet() ?: emptySet()

    fun save(collapsedProviderIds: Set<String>) {
        prefs.edit().putStringSet(COLLAPSED_IDS_KEY, HashSet(collapsedProviderIds)).apply()
    }

    private companion object {
        const val COLLAPSED_IDS_KEY = "model_sheet_collapsed_ids"
    }
}

@Composable
internal fun SettingsGroupHeader(
    text: String,
    expanded: Boolean? = null,
    onToggle: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .let { if (onToggle != null) it.clickable(onClick = onToggle) else it }
            .padding(start = Spacing.md, end = Spacing.sm, top = Spacing.lg, bottom = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
            fontWeight = FontWeight.Normal,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        if (expanded != null) {
            ExpandableChevronIcon(
                expanded = expanded,
                style = ChevronRotationStyle.RIGHT_DOWN,
                size = 16.dp,
                tint = MaterialTheme.semanticColors.subtleText
            )
        }
    }
}

/** 仅选择对话目标；本机安装、切换服务和外接配置都在助手设置的本地模型页。 */
@Composable
internal fun ModelSelectionPage(activity: AssistantManageActivity) {
    val collapseStore = remember { ModelSheetCollapseStore(activity) }
    var collapsed by remember { mutableStateOf(collapseStore.collapsedProviderIds()) }
    var query by rememberSaveable { mutableStateOf("") }
    var entries by remember { mutableStateOf<List<ProviderEntry>?>(null) }
    var custom by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<Int?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(activity) {
        val manager = LocalModelManager.get(activity)
        activity.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val sessions = manager.status.map { it.stage to it.runTarget }.distinctUntilChanged()
            sessions.combine(LocalModelSelection.get(activity).changes) { _, _ -> Unit }.collectLatest {
                entries = withContext(Dispatchers.IO) { AssistantModelPicker.configuredProviderEntries(activity) }
            }
        }
    }

    fun select(action: () -> Int?) {
        if (saving) return
        saving = true
        error = null
        scope.launch {
            error = withContext(Dispatchers.IO) { action() }
            if (error == null) activity.finish()
            saving = false
        }
    }
    val field = custom
    if (field != null) {
        val cancel = { custom = null; error = null }
        BackHandler(onBack = cancel)
        ManagePage(title = stringResource(R.string.ai_agent_custom_model), onBack = cancel, bottomBar = {
            ManageBottomBar(onCancel = cancel, confirming = saving, confirmEnabled = field.isNotBlank(), onConfirm = {
                select { AssistantModelPicker.selectExternalModel(activity, "custom", field.trim(), editCustom = true) }
            })
        }) {
            Column(Modifier.fillMaxWidth().padding(Spacing.lg)) {
                AppTextField(value = field, onValueChange = { custom = it },
                    label = stringResource(R.string.ai_assistant_custom_model_hint))
                error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        }
        return
    }

    ManagePage(title = stringResource(R.string.ai_assistant_model_picker_title), onBack = { activity.finish() },
        actions = {
            TextButton(enabled = !saving, onClick = {
                AssistantManageActivity.start(activity, AssistantManageActivity.SECTION_PROVIDERS)
            }) { Text(stringResource(R.string.ai_agent_providers_title)) }
        }) {
        Column(Modifier.fillMaxSize().padding(horizontal = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            ModelSearchField(query = query, onQueryChange = { query = it },
                placeholder = stringResource(R.string.provider_filter_models_hint))
            error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            val providers = entries
            if (providers == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                return@Column
            }
            val search = query.trim()
            val visible = providers.mapNotNull { provider ->
                if (search.isEmpty() || provider.label.contains(search, ignoreCase = true)) provider
                else provider.models.filter { it.name.contains(search, ignoreCase = true) }
                    .takeIf { it.isNotEmpty() }?.let { provider.copy(models = it) }
            }
            if (visible.isEmpty()) Text(stringResource(AppR.string.acs_model_search_empty),
                Modifier.padding(Spacing.lg), color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                visible.forEach { provider ->
                    val expanded = search.isNotEmpty() || provider.id !in collapsed
                    item(key = provider.id) {
                        CollapsibleGroupHeader("${provider.label} (${provider.models.size})", expanded) {
                            if (search.isEmpty()) {
                                collapsed = if (expanded) collapsed + provider.id else collapsed - provider.id
                                collapseStore.save(collapsed)
                            }
                        }
                        if (expanded) SettingsGroup(color = ideThemeColor(AppR.attr.colorSurfaceContainer)) {
                            if (provider.models.isEmpty() && provider.id != "custom") {
                                Text(stringResource(if (provider.id == PROVIDER_ID) AppR.string.acs_local_picker_empty
                                    else R.string.ai_agent_provider_incomplete), Modifier.padding(Spacing.lg),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            provider.models.forEachIndexed { index, choice ->
                                if (index > 0) SettingsDivider()
                                val label = when {
                                    choice is Choice.Device -> stringResource(AppR.string.acs_local_managed_label, choice.name)
                                    provider.id == PROVIDER_ID -> stringResource(AppR.string.acs_local_external_label, choice.name)
                                    else -> choice.name
                                }
                                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                                    .semantics { selected = choice.selected }
                                    .clickable(enabled = !saving) {
                                        if (choice.selected) activity.finish()
                                        else select { AssistantModelPicker.select(activity, provider.id, choice) }
                                    }.padding(horizontal = Spacing.lg, vertical = Spacing.sm),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    ModelLogoIcon(modelName = choice.name, size = 20.dp)
                                    Spacer(Modifier.width(Spacing.md))
                                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                                        color = if (choice.selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    if (choice.selected) Icon(FeatherIcons.Check, stringResource(R.string.ai_assistant_model_current),
                                        Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                            if (provider.id == "custom") {
                                SettingsRow(title = stringResource(R.string.ai_agent_custom_model),
                                    enabled = !saving, onClick = { error = null; custom = ApiKey.getCustomModel() })
                            }
                        }
                    }
                }
            }
        }
    }
}
