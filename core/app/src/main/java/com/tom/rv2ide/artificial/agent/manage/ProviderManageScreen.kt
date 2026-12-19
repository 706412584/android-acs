/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  This program is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.artificial.agent.manage

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tom.rv2ide.ai.protocol.ModelProtocolType
import com.tom.rv2ide.artificial.agent.ClientIdentityTemplates
import com.tom.rv2ide.artificial.agent.ContextSizeParser
import com.tom.rv2ide.artificial.agent.ProviderConfig
import com.tom.rv2ide.artificial.agent.ProviderConfigStore
import com.tom.rv2ide.artificial.agent.ProviderKeyIssue
import com.tom.rv2ide.artificial.agent.ProviderUrlValidator
import com.tom.rv2ide.artificial.agent.compose.compat.AppTextField
import com.tom.rv2ide.artificial.agent.compose.compat.ExpandableChevronIcon
import com.tom.rv2ide.artificial.agent.compose.compat.dialogTextFieldColors
import com.tom.rv2ide.artificial.agent.compose.components.independent.ProviderLogoIcon
import com.tom.rv2ide.artificial.agent.compose.components.independent.ProviderProtocol
import com.tom.rv2ide.artificial.agent.compose.components.independent.ProviderSelectionTarget
import com.tom.rv2ide.artificial.agent.compose.components.independent.SettingsDivider
import com.tom.rv2ide.artificial.agent.compose.components.independent.SettingsGroup
import com.tom.rv2ide.artificial.agent.compose.components.independent.SettingsGroupHeader
import com.tom.rv2ide.artificial.agent.compose.theme.AIEditorTheme
import com.tom.rv2ide.artificial.agent.compose.theme.AppThemePreset
import com.tom.rv2ide.artificial.agent.compose.theme.Spacing
import com.tom.rv2ide.buildinfo.BuildInfo
import com.tom.rv2ide.resources.R
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertTriangle
import compose.icons.feathericons.Check
import compose.icons.feathericons.ChevronDown
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.Cpu
import compose.icons.feathericons.Download
import compose.icons.feathericons.Globe
import compose.icons.feathericons.Key
import compose.icons.feathericons.Layers
import compose.icons.feathericons.Lock
import compose.icons.feathericons.Plus
import compose.icons.feathericons.Sliders
import compose.icons.feathericons.Trash2
import compose.icons.feathericons.X
import kotlinx.coroutines.launch
import com.tom.rv2ide.R as AppR

/**
 * 槽位名的字符串资源 id（与 ProviderConfig.SLOT_ORDER 一致：main/haiku/sonnet/opus）。
 *
 * <p>存资源 id 而非字面量：顶层 val 无法调用 `stringResource`，文案在 Composable
 * 作用域内按槽位解析。
 */
private val SLOT_LABEL_RES =
  listOf(
    R.string.ai_agent_provider_slot_main,
    R.string.manage_provider_slot_second,
    R.string.manage_provider_slot_third,
    R.string.manage_provider_slot_fourth,
  )

/** 1M 窗口的 token 数，由解析器算出，避免在 UI 里散落字面量。 */
private val ONE_M_TOKENS: Int = ContextSizeParser.parse("1m")

/**
 * 按勾选态给模型名加/去 `[1m]` 后缀。
 *
 * <p>先 [ContextSizeParser.stripSuffix] 剥掉已有后缀再附新后缀——直接拼接会把
 * `foo[200k]` 变成 `foo[200k][1m]` 这种非法值（解析器只看最后一个后缀，语义被静默改写）。
 * 基名为空时原样返回（空槽位无法承载后缀）。
 */
private fun with1mSuffix(
  model: String,
  checked: Boolean,
): String {
  val base = ContextSizeParser.stripSuffix(model)
  if (base.isEmpty()) return base
  return if (checked) "$base[${ContextSizeParser.format(ONE_M_TOKENS)}]" else base
}

/**
 * 服务商列表上弹出新建或编辑表单。`mode` 为 null 时只显示列表，"preset" 进入预设选择，
 * "new" 新建服务商，其他值为正在编辑的服务商 id。
 *
 * <p>草稿用 `remember(draftKey)` 隔离：换记录/新建即重建，不串数据；API Key 只留在
 * 组合内存里，不进 saved state。
 */
@Composable
fun ProviderManageScreen(
  records: List<ManageProviderItem>,
  presets: List<com.tom.rv2ide.artificial.agent.ProviderPresets.Preset>,
  onSave: suspend (ManageProviderItem) -> String?,
  onDelete: suspend (String) -> Unit,
  onFetchModels: suspend (ManageProviderItem) -> Pair<List<String>, String>,
  onBack: () -> Unit,
) {
  var mode by remember { mutableStateOf<String?>(null) }
  var prefilled by remember { mutableStateOf<ManageProviderItem?>(null) }

  androidx.activity.compose.BackHandler(enabled = mode == "preset") { mode = null }
  if (mode == "preset") {
    PresetPickPage(
      presets = presets,
      onPick = { preset ->
        prefilled = preset.toManageDraft()
        mode = "new"
      },
      onBack = { mode = null },
    )
    return
  }

  ProviderListPage(
    records = records,
    onEdit = { mode = it.id },
    onDelete = onDelete,
    onAddFromPreset = { mode = "preset" },
    onAddCustom = { mode = "new" },
    onBack = onBack,
  )

  val editingKey = mode ?: return
  // 预设草稿也有 id，不能用 id 判断是否新建。
  val isNew = editingKey == "new"
  val existing = if (isNew) prefilled else (records.firstOrNull { it.id == editingKey } ?: return)

  fun closeEditor() {
    prefilled = null
    mode = null
  }
  AIEditorTheme(followHostFrame = false, presetOverride = AppThemePreset.DEFAULT) {
    ProviderEditDialog(
      existing = existing,
      isNew = isNew,
      onFetchModels = onFetchModels,
      onCancel = ::closeEditor,
      onSave = { item -> onSave(item).also { error -> if (error == null) closeEditor() } },
    )
  }
}

@Composable
private fun ProviderListPage(
  records: List<ManageProviderItem>,
  onEdit: (ManageProviderItem) -> Unit,
  onDelete: suspend (String) -> Unit,
  onAddFromPreset: () -> Unit,
  onAddCustom: () -> Unit,
  onBack: () -> Unit,
) {
  val scope = rememberCoroutineScope()
  var pendingDelete by remember { mutableStateOf<ManageProviderItem?>(null) }

  ManagePage(
    title = stringResource(R.string.ai_agent_providers_title),
    onBack = onBack,
    // 添加动作收进顶栏，不再靠列表顶部两行按钮占位。
    actions = {
      TextButton(onClick = onAddFromPreset) {
        Text(stringResource(R.string.ai_agent_provider_from_preset))
      }
      TextButton(onClick = onAddCustom) {
        Icon(
          FeatherIcons.Plus,
          contentDescription = null,
          modifier = Modifier.size(16.dp),
          tint = MaterialTheme.colorScheme.primary,
        )
        Text(
          stringResource(R.string.manage_custom),
          modifier = Modifier.padding(start = 4.dp),
        )
      }
    },
  ) {
    Column(
      modifier =
        Modifier
          .fillMaxSize()
          .verticalScroll(rememberScrollState())
          .padding(horizontal = Spacing.md),
    ) {
      // 「默认请求头」紧凑条目：不展开大输入框，点一下弹窗编辑；有值时用主题色高亮。
      var globalUa by remember {
        mutableStateOf(
          com.tom.rv2ide.artificial.agent.ProviderConfigStore
            .globalUserAgent(),
        )
      }
      var showGlobalDialog by remember { mutableStateOf(false) }
      SettingsGroup(
        modifier = Modifier.padding(bottom = Spacing.xs),
        color = ideThemeColor(com.tom.rv2ide.R.attr.colorSurfaceContainer),
      ) {
        Row(
          modifier =
            Modifier
              .fillMaxWidth()
              .clickable { showGlobalDialog = true }
              .padding(horizontal = Spacing.lg, vertical = 11.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = "默认请求头",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
              text = globalUa.ifBlank { "未设置（使用系统默认）" },
              style = MaterialTheme.typography.bodySmall,
              color =
                if (globalUa.isBlank()) {
                  MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                  MaterialTheme.colorScheme.primary
                },
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }
      if (showGlobalDialog) {
        var dlgUa by remember { mutableStateOf(globalUa) }
        var dlgHeaders by remember {
          mutableStateOf(
            com.tom.rv2ide.artificial.agent.ProviderConfigStore
              .globalExtraHeaders(),
          )
        }
        androidx.compose.material3.AlertDialog(
          onDismissRequest = { showGlobalDialog = false },
          title = { Text("默认请求头") },
          text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
              AppTextField(
                value = dlgUa,
                onValueChange = { dlgUa = it },
                label = "User-Agent（可选）",
                placeholder = "留空用系统默认；如 curl/8.0",
              )
              AppTextField(
                value = dlgHeaders,
                onValueChange = { dlgHeaders = it },
                label = "额外请求头（每行 Key: Value）",
                placeholder = "X-Example: value",
                singleLine = false,
                minLines = 2,
              )
            }
          },
          confirmButton = {
            androidx.compose.material3.TextButton(
              onClick = {
                com.tom.rv2ide.artificial.agent.ProviderConfigStore
                  .setGlobalUserAgent(dlgUa.trim())
                com.tom.rv2ide.artificial.agent.ProviderConfigStore
                  .setGlobalExtraHeaders(dlgHeaders.trim())
                globalUa = dlgUa.trim()
                showGlobalDialog = false
              },
            ) { Text("保存") }
          },
          dismissButton = {
            androidx.compose.material3.TextButton(onClick = { showGlobalDialog = false }) {
              Text("取消")
            }
          },
        )
      }
      if (records.isEmpty()) {
        Text(
          text = stringResource(R.string.manage_provider_empty),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(top = Spacing.lg),
        )
      } else {
        SettingsGroupHeader(
          text = stringResource(R.string.manage_configured_count, records.size),
        )
        records.forEach { item ->
          // 卡片色取 IDE 主题的 colorSurfaceContainer：比页面背景（colorBackground）
          // 深/浅一档，卡片才看得见轮廓。不传则用助手面板语义色 cardSurface——那来自
          // 另一套预设，与 IDE 主题不同源（用户实测：页面背景没跟随 IDE 配色）。
          SettingsGroup(
            modifier = Modifier.padding(bottom = Spacing.xs),
            color = ideThemeColor(com.tom.rv2ide.R.attr.colorSurfaceContainer),
          ) {
            Row(
              modifier =
                Modifier
                  .fillMaxWidth()
                  .clickable { onEdit(item) }
                  .padding(horizontal = Spacing.lg, vertical = 11.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              ProviderLogoIcon(
                provider =
                  ProviderSelectionTarget(
                    id = item.id,
                    name = item.label,
                    protocol = item.protocol.toUi(),
                  ),
                size = 20.dp,
              )
              Column(modifier = Modifier.weight(1f).padding(start = Spacing.md)) {
                Text(
                  text = item.label.ifBlank { item.baseUrl },
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurface,
                )
                val noUrl = stringResource(R.string.manage_provider_no_url)
                Text(
                  text =
                    if (item.usable) {
                      "${item.mainModel} · ${item.baseUrl}"
                    } else {
                      val status = stringResource(R.string.ai_agent_provider_incomplete)
                      "$status · ${item.baseUrl.ifBlank { noUrl }}"
                    },
                  style = MaterialTheme.typography.bodySmall,
                  color =
                    if (item.usable) {
                      MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                      MaterialTheme.colorScheme.error
                    },
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
              IconButton(onClick = { pendingDelete = item }) {
                Icon(
                  FeatherIcons.Trash2,
                  contentDescription = stringResource(R.string.delete),
                  tint = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.size(16.dp),
                )
              }
            }
          }
        }
      }
    }
  }

  val target = pendingDelete
  if (target != null) {
    androidx.compose.material3.AlertDialog(
      onDismissRequest = { pendingDelete = null },
      title = { Text(stringResource(R.string.manage_provider_delete_title)) },
      text = {
        Text(
          stringResource(
            R.string.manage_provider_delete_confirm,
            target.label.ifBlank { target.baseUrl },
          ),
        )
      },
      confirmButton = {
        TextButton(onClick = {
          pendingDelete = null
          scope.launch { onDelete(target.id) }
        }) {
          Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
        }
      },
      dismissButton = {
        TextButton(onClick = { pendingDelete = null }) {
          Text(stringResource(R.string.cancel))
        }
      },
    )
  }
}

@Composable
private fun PresetPickPage(
  presets: List<com.tom.rv2ide.artificial.agent.ProviderPresets.Preset>,
  onPick: (com.tom.rv2ide.artificial.agent.ProviderPresets.Preset) -> Unit,
  onBack: () -> Unit,
) {
  ManagePage(title = stringResource(R.string.ai_agent_provider_from_preset), onBack = onBack) {
    Column(
      modifier =
        Modifier
          .fillMaxSize()
          .verticalScroll(rememberScrollState())
          .padding(horizontal = Spacing.md),
    ) {
      Text(
        text = stringResource(R.string.manage_provider_preset_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = Spacing.sm),
      )
      presets.forEach { preset ->
        SettingsGroup(
          modifier = Modifier.padding(bottom = Spacing.xs),
          color = ideThemeColor(com.tom.rv2ide.R.attr.colorSurfaceContainer),
        ) {
          Row(
            modifier =
              Modifier
                .fillMaxWidth()
                .clickable { onPick(preset) }
                .padding(horizontal = Spacing.lg, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            ProviderLogoIcon(
              provider =
                ProviderSelectionTarget(
                  id = preset.getId(),
                  name = preset.getLabel(),
                  protocol = ProviderProtocol.OPENAI_COMPATIBLE,
                ),
              size = 20.dp,
            )
            Column(modifier = Modifier.weight(1f).padding(start = Spacing.md)) {
              Text(
                text = preset.getLabel(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
              )
              Text(
                text = preset.getBaseUrl(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun ProviderEditDialog(
  existing: ManageProviderItem?,
  isNew: Boolean,
  onFetchModels: suspend (ManageProviderItem) -> Pair<List<String>, String>,
  onCancel: () -> Unit,
  onSave: suspend (ManageProviderItem) -> String?,
) {
  val draftKey = existing?.id ?: "new"
  var label by remember(draftKey) { mutableStateOf(existing?.label ?: "") }
  var baseUrl by remember(draftKey) { mutableStateOf(existing?.baseUrl ?: "") }
  var apiKey by remember(draftKey) { mutableStateOf(existing?.apiKey ?: "") }
  var apiKeyVisible by remember(draftKey) { mutableStateOf(false) }
  var userAgent by remember(draftKey) { mutableStateOf(existing?.userAgent ?: "") }
  var extraHeaders by remember(draftKey) { mutableStateOf(existing?.extraHeaders ?: "") }
  val identityTemplate =
    remember(extraHeaders) {
      ClientIdentityTemplates.detectIdentityTemplate(extraHeaders)
    }
  val staleIdentity =
    remember(extraHeaders) {
      ClientIdentityTemplates.findStaleIdentityTemplate(extraHeaders, BuildInfo.VERSION_NAME_SIMPLE)
    }
  // 多 key 草稿：弹窗确定后只回写这里，最终「保存服务商」才落盘。
  var keysDraft by remember(draftKey) { mutableStateOf(existing?.keys.orEmpty()) }
  var activeKeyId by remember(draftKey) { mutableStateOf(existing?.activeKeyId.orEmpty()) }
  var keyRotationEnabled by remember(draftKey) {
    mutableStateOf(existing?.keyRotationEnabled ?: false)
  }
  var rotationStatusCodes by remember(draftKey) {
    mutableStateOf(existing?.rotationStatusCodes ?: listOf(401, 403, 402, 429))
  }
  var rotationStrategy by remember(draftKey) {
    mutableStateOf(existing?.rotationStrategy ?: ProviderConfig.ROTATION_STRATEGY_STICKY)
  }
  var showKeyManager by remember(draftKey) { mutableStateOf(false) }
  var protocol by remember(draftKey) { mutableStateOf(existing?.protocol ?: ModelProtocolType.OPENAI_COMPATIBLE) }
  var slots by remember(draftKey) {
    mutableStateOf(List(4) { i -> existing?.slots?.getOrNull(i).orEmpty() })
  }

  var urlEdited by remember(draftKey) { mutableStateOf(false) }
  val keyIssue =
    remember(draftKey) {
      existing?.id?.takeIf { it.isNotEmpty() }?.let { ProviderConfigStore.keyIssue(it) }
    }
  val address = remember(baseUrl) { ProviderUrlValidator.validate(baseUrl.trim()) }
  val publicHttp = address.outcome == ProviderUrlValidator.Outcome.CLEARTEXT_PUBLIC
  val urlError =
    when (address.outcome) {
      ProviderUrlValidator.Outcome.BLANK -> if (urlEdited) stringResource(R.string.manage_provider_url_required) else null
      ProviderUrlValidator.Outcome.INVALID -> stringResource(AppR.string.ws_invalid_url)
      else -> null
    }
  var submitted by remember(draftKey) { mutableStateOf(false) }
  var saveError by remember(draftKey) { mutableStateOf<String?>(null) }
  var saving by remember(draftKey) { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  val nameFocus = remember { FocusRequester() }
  val urlFocus = remember { FocusRequester() }
  val keyFocus = remember { FocusRequester() }
  val mainFocus = remember { FocusRequester() }

  // 编辑框、弹窗和保存共用同一份主密钥草稿；没有主密钥时，手填的值成为新条目。
  val effectiveKeys =
    remember(keysDraft, activeKeyId, apiKey) {
      val value = apiKey.trim()
      when {
        activeKeyId.isNotEmpty() -> {
          keysDraft.map { if (it.id == activeKeyId) it.copy(value = value) else it }
        }

        value.isNotEmpty() -> {
          keysDraft + ManageProviderKey.draft(value)
        }

        else -> {
          keysDraft
        }
      }
    }

  fun currentDraft(): ManageProviderItem =
    ManageProviderItem.draft(
      // 编辑沿用原 id；新建沿用草稿 id（从预设进来时即预设 id，见 toManageDraft）。
      // 两者都为空才回退 label（完全自定义新建）。
      id = existing?.id.orEmpty(),
      label = label.trim(),
      baseUrl = baseUrl.trim(),
      apiKey = apiKey.trim(),
      slots = slots.map { it.trim() },
      protocol = protocol,
      userAgent = userAgent.trim(),
      extraHeaders = extraHeaders.trim(),
      keys = effectiveKeys,
      activeKeyId = activeKeyId,
      keyRotationEnabled = keyRotationEnabled,
      rotationStatusCodes = rotationStatusCodes,
      rotationStrategy = rotationStrategy,
    )

  // 连接信息变化后不再展示上一地址或账号的模型列表，包括尚未返回的请求。
  var fetchResult by remember(baseUrl, protocol, effectiveKeys, userAgent, extraHeaders) {
    mutableStateOf<Pair<List<String>, String>?>(null)
  }
  var fetching by remember { mutableStateOf(false) }
  val catalog = fetchResult?.first.orEmpty()
  val fields: @Composable () -> Unit = {
    val colors = MaterialTheme.colorScheme
    val card = if (colors.surface.luminance() < .5f) colors.surfaceContainer else colors.surfaceContainerLowest
    val focus = LocalFocusManager.current
    Column(
      Modifier
        .fillMaxWidth()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 14.dp, vertical = 10.dp),
      verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
      keyIssue?.let { issue ->
        val message =
          stringResource(
            when (issue) {
              ProviderKeyIssue.UNREADABLE -> R.string.manage_provider_key_unreadable
              ProviderKeyIssue.UNAVAILABLE -> R.string.manage_provider_key_unavailable
            },
          )
        Row(
          Modifier
            .fillMaxWidth()
            .background(colors.errorContainer.copy(alpha = .55f), MaterialTheme.shapes.medium)
            .padding(Spacing.md),
          horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
          Icon(FeatherIcons.AlertTriangle, null, Modifier.size(18.dp), tint = colors.error)
          Text(
            message,
            color = colors.onErrorContainer,
            style = MaterialTheme.typography.bodySmall,
          )
        }
      }
      SettingsGroup(color = card) {
        FormRow(FeatherIcons.Globe, stringResource(AppR.string.ws_provider_connection)) {
          ProtocolMenu(protocol) { protocol = it }
        }
        SettingsDivider()
        ProviderField(
          label = stringResource(R.string.ai_agent_provider_name),
          value = label,
          onValueChange = { label = it },
          placeholder = stringResource(R.string.manage_provider_name_hint),
          modifier = Modifier.focusRequester(nameFocus),
          next = urlFocus,
          error = if (submitted && label.isBlank()) stringResource(R.string.manage_provider_name_required) else null,
        )
        SettingsDivider()
        var urlFocused by remember { mutableStateOf(false) }
        val anthropic = protocol == ModelProtocolType.ANTHROPIC_MESSAGES
        ProviderField(
          label = stringResource(R.string.ai_agent_provider_base_url),
          value = baseUrl,
          onValueChange = {
            baseUrl = it
            urlEdited = true
          },
          placeholder = if (anthropic) "https://api.anthropic.com" else "https://api.deepseek.com/v1",
          modifier = Modifier.focusRequester(urlFocus).onFocusChanged { urlFocused = it.isFocused },
          keyboardType = KeyboardType.Uri,
          next = keyFocus,
          error = urlError,
        )
        if (publicHttp) {
          Column(
            Modifier
              .padding(horizontal = Spacing.sm)
              .background(colors.errorContainer.copy(alpha = .55f), MaterialTheme.shapes.medium)
              .padding(start = Spacing.md, end = Spacing.md, top = Spacing.sm),
          ) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
              Icon(FeatherIcons.AlertTriangle, null, Modifier.size(18.dp), tint = colors.error)
              Text(
                stringResource(AppR.string.ws_http_warning),
                color = colors.error,
                style = MaterialTheme.typography.bodySmall,
              )
            }
            TextButton(
              modifier = Modifier.align(Alignment.End),
              onClick = { baseUrl = "https:" + baseUrl.trim().substringAfter(':') },
            ) {
              Icon(FeatherIcons.Lock, null, Modifier.size(16.dp))
              Text(stringResource(AppR.string.ws_https), Modifier.padding(start = Spacing.sm))
            }
          }
        } else if (urlFocused && urlError == null) {
          Text(
            stringResource(
              if (anthropic) {
                R.string.manage_provider_url_hint_anthropic
              } else {
                R.string.manage_provider_url_hint_openai
              },
            ),
            Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.xs),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
          )
        }
        SettingsDivider()
        ProviderField(
          label = stringResource(R.string.ai_agent_provider_api_key),
          value = apiKey,
          onValueChange = { apiKey = it },
          placeholder = stringResource(AppR.string.ws_provider_key_hint),
          modifier = Modifier.focusRequester(keyFocus),
          keyboardType = KeyboardType.Password,
          next = mainFocus,
          visualTransformation = if (apiKeyVisible) VisualTransformation.None else PasswordVisualTransformation(),
          trailingIcon = { KeyVisibilityButton(apiKeyVisible) { apiKeyVisible = !apiKeyVisible } },
        )
        SettingsDivider()
        val enabledCount = effectiveKeys.count { it.enabled && it.value.isNotBlank() }
        FormRow(
          FeatherIcons.Key,
          stringResource(R.string.ai_agent_provider_multi_key_manage),
          onClick = {
            focus.clearFocus()
            apiKeyVisible = false
            showKeyManager = true
          },
        ) {
          if (effectiveKeys.isNotEmpty()) {
            Text(
              stringResource(R.string.ai_agent_provider_multi_key_summary, enabledCount, effectiveKeys.size),
              style = MaterialTheme.typography.bodySmall,
              color = colors.onSurfaceVariant,
            )
          }
          Icon(FeatherIcons.ChevronRight, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
        }
        if (effectiveKeys.isNotEmpty() && enabledCount == 0) {
          Text(
            stringResource(R.string.ai_agent_provider_multi_key_all_disabled),
            Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm),
            style = MaterialTheme.typography.bodySmall,
            color = colors.error,
          )
        }
      }
      SettingsGroup(color = card) {
        FormRow(FeatherIcons.Cpu, stringResource(AppR.string.ws_provider_models)) {
          TextButton(
            enabled = !fetching && address.ok,
            onClick = {
              focus.clearFocus()
              val draft = currentDraft()
              fetching = true
              fetchResult = null
              scope.launch {
                fetchResult = onFetchModels(draft)
                fetching = false
              }
            },
          ) {
            Icon(FeatherIcons.Download, null, Modifier.size(16.dp))
            Text(
              stringResource(
                if (fetching) {
                  R.string.ai_agent_provider_fetching
                } else {
                  R.string.ai_agent_provider_fetch_models
                },
              ),
              Modifier.padding(start = Spacing.xs),
            )
          }
        }
        fetchResult?.let { (_, error) ->
          Text(
            when {
              error.isNotEmpty() -> error
              catalog.isEmpty() -> stringResource(R.string.ai_agent_provider_fetch_empty)
              else -> stringResource(R.string.ai_agent_provider_fetch_ok, catalog.size)
            },
            Modifier.padding(start = Spacing.lg, end = Spacing.lg, bottom = Spacing.sm),
            style = MaterialTheme.typography.bodySmall,
            color = if (catalog.isEmpty()) colors.error else colors.primary,
          )
        }

        val modelField: @Composable (Int) -> Unit = { index ->
          SettingsDivider()
          ProviderModelField(
            label = stringResource(SLOT_LABEL_RES[index]),
            value = slots[index],
            onChange = { model -> slots = slots.toMutableList().also { it[index] = model } },
            catalog = catalog,
            mainFocus = if (index == 0) mainFocus else null,
            showError = submitted && index == 0 && slots[index].isBlank(),
          )
        }
        modelField(0)
        SettingsDivider()
        val additional = slots.drop(1).count { it.isNotBlank() }
        ProviderOptions(
          icon = FeatherIcons.Layers,
          title = stringResource(AppR.string.ws_provider_more_models),
          summary =
            if (additional == 0) {
              stringResource(AppR.string.ws_provider_follow_main)
            } else {
              stringResource(R.string.manage_configured_count, additional)
            },
        ) {
          for (index in 1..slots.lastIndex) modelField(index)
        }
      }
      SettingsGroup(color = card) {
        ProviderOptions(
          icon = FeatherIcons.Sliders,
          title = stringResource(AppR.string.ws_provider_headers),
          summary =
            if (userAgent.isBlank() && extraHeaders.isBlank()) {
              stringResource(AppR.string.ws_provider_defaults)
            } else {
              stringResource(R.string.ai_assistant_model_configured)
            },
        ) {
          Column(
            Modifier.padding(start = Spacing.md, end = Spacing.md, bottom = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
          ) {
            IdentityTemplatePicker(
              selected = identityTemplate,
              onSelect = { template ->
                extraHeaders =
                  ClientIdentityTemplates.applyIdentityTemplate(extraHeaders, template, BuildInfo.VERSION_NAME_SIMPLE)
              },
            )
            staleIdentity?.let { stale ->
              Text(
                stringResource(AppR.string.ws_client_identity_stale, stale.savedVersion),
                style = MaterialTheme.typography.bodySmall,
                color = colors.error,
              )
            }
            if (identityTemplate == ClientIdentityTemplates.IdentityTemplate.CODEX) {
              TextButton(
                onClick = {
                  val rotated =
                    ClientIdentityTemplates.rotateCodexSessionId(extraHeaders, ClientIdentityTemplates.newSessionId())
                  if (rotated != null) extraHeaders = rotated
                },
              ) {
                Text(stringResource(AppR.string.ws_client_identity_rotate))
              }
            }
            AppTextField(
              value = userAgent,
              onValueChange = { userAgent = it },
              label = stringResource(AppR.string.ws_user_agent),
              placeholder = stringResource(AppR.string.ws_user_agent_hint),
              keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
              colors = dialogTextFieldColors(),
            )
            AppTextField(
              value = extraHeaders,
              onValueChange = { extraHeaders = it },
              label = stringResource(AppR.string.ws_extra_headers),
              placeholder = stringResource(AppR.string.ws_headers_hint),
              singleLine = false,
              minLines = 2,
              colors = dialogTextFieldColors(),
            )
          }
        }
      }
    }
  }

  Dialog(
    onDismissRequest = { if (!saving) onCancel() },
    properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
  ) {
    val scheme = MaterialTheme.colorScheme
    Surface(
      modifier =
        Modifier
          .imePadding()
          .widthIn(max = 520.dp)
          .fillMaxWidth(.92f)
          .heightIn(max = (LocalConfiguration.current.screenHeightDp * .88f).dp),
      shape = RoundedCornerShape(26.dp),
      color = scheme.surface,
    ) {
      Column {
        Row(
          modifier = Modifier.fillMaxWidth().padding(start = 18.dp, top = 10.dp, end = 6.dp, bottom = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Box(
            Modifier.size(40.dp).background(scheme.primaryContainer, RoundedCornerShape(13.dp)),
            contentAlignment = Alignment.Center,
          ) {
            ProviderLogoIcon(
              existing?.let {
                ProviderSelectionTarget(id = it.id, name = it.label, protocol = protocol.toUi())
              },
            )
          }
          Text(
            stringResource(if (isNew) R.string.ai_agent_provider_add else R.string.manage_provider_edit_title),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleLarge,
          )
          IconButton(onClick = onCancel, enabled = !saving) {
            Icon(FeatherIcons.X, stringResource(R.string.common_close), Modifier.size(20.dp))
          }
        }
        HorizontalDivider(color = scheme.outlineVariant.copy(alpha = .6f))
        Box(Modifier.weight(1f, fill = false)) { fields() }
        saveError?.let {
          Text(
            it,
            Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall,
            color = scheme.error,
          )
        }
        ManageBottomBar(
          onCancel = onCancel,
          confirming = saving,
          confirmEnabled = address.ok,
          onConfirm = {
            submitted = true
            if (label.isBlank() || slots.first().isBlank()) {
              if (label.isBlank()) nameFocus.requestFocus() else mainFocus.requestFocus()
              return@ManageBottomBar
            }
            val item = currentDraft()
            saving = true
            saveError = null
            scope.launch {
              val error = onSave(item)
              saving = false
              if (error != null) saveError = error
            }
          },
        )
      }
    }
  }

  if (showKeyManager) {
    ProviderMultiKeyDialog(
      providerId = existing?.id.orEmpty(),
      providerName = label.trim(),
      initialKeys = effectiveKeys,
      initialActiveKeyId = activeKeyId,
      initialRotationEnabled = keyRotationEnabled,
      initialRotationStatusCodes = rotationStatusCodes,
      initialRotationStrategy = rotationStrategy,
      onDismiss = { showKeyManager = false },
      onConfirm = { newKeys, newActive, rotation, codes, strategy ->
        keysDraft = newKeys
        activeKeyId = newActive
        keyRotationEnabled = rotation
        rotationStatusCodes = codes
        rotationStrategy = strategy
        // 主编辑框始终显示当前主 key 的值。
        apiKey = newKeys.firstOrNull { it.id == newActive }?.value.orEmpty()
        showKeyManager = false
      },
    )
  }
}

@Composable
private fun FormRow(
  icon: ImageVector,
  title: String,
  onClick: (() -> Unit)? = null,
  actions: @Composable () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  Row(
    Modifier
      .fillMaxWidth()
      .then(if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick))
      .heightIn(min = 48.dp)
      .padding(start = Spacing.lg, end = Spacing.md),
    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(icon, null, Modifier.size(17.dp), tint = colors.primary)
    Text(
      title,
      Modifier.weight(1f),
      style =
        if (onClick == null) {
          MaterialTheme.typography.titleMedium
        } else {
          MaterialTheme.typography.bodyMedium
        },
      color = colors.onSurface,
    )
    actions()
  }
}

@Composable
private fun IdentityTemplatePicker(
  selected: ClientIdentityTemplates.IdentityTemplate,
  onSelect: (ClientIdentityTemplates.IdentityTemplate) -> Unit,
) {
  var open by remember { mutableStateOf(false) }
  val colors = MaterialTheme.colorScheme
  val labels =
    mapOf(
      ClientIdentityTemplates.IdentityTemplate.CUSTOM to
        stringResource(AppR.string.ws_client_identity_custom),
      ClientIdentityTemplates.IdentityTemplate.CLAUDE_CODE to
        stringResource(AppR.string.ws_client_identity_claude),
      ClientIdentityTemplates.IdentityTemplate.CODEX to
        stringResource(AppR.string.ws_client_identity_codex),
      ClientIdentityTemplates.IdentityTemplate.OPENCODE to
        stringResource(AppR.string.ws_client_identity_opencode),
    )
  Row(
    Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
  ) {
    Text(
      stringResource(AppR.string.ws_client_identity),
      modifier = Modifier.weight(1f),
      style = MaterialTheme.typography.bodyMedium,
      color = colors.onSurface,
    )
    Box {
      TextButton(onClick = { open = true }, modifier = Modifier.widthIn(max = 184.dp)) {
        Text(
          labels.getValue(selected),
          Modifier.weight(1f, fill = false),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          style = MaterialTheme.typography.labelLarge,
        )
        Icon(
          FeatherIcons.ChevronDown,
          stringResource(AppR.string.ws_client_identity),
          Modifier.padding(start = Spacing.xs).size(16.dp),
        )
      }
      DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
        ClientIdentityTemplates.IdentityTemplate.values().forEach { template ->
          DropdownMenuItem(
            text = {
              Text(
                labels.getValue(template),
                color = if (template == selected) colors.primary else colors.onSurface,
              )
            },
            trailingIcon =
              if (template == selected) {
                { Icon(FeatherIcons.Check, null, Modifier.size(18.dp), tint = colors.primary) }
              } else {
                null
              },
            onClick = {
              onSelect(template)
              open = false
            },
          )
        }
      }
    }
  }
}

@Composable
private fun ProtocolMenu(
  protocol: ModelProtocolType,
  onSelect: (ModelProtocolType) -> Unit,
) {
  var open by remember { mutableStateOf(false) }
  val options =
    listOf(
      ModelProtocolType.OPENAI_COMPATIBLE to stringResource(R.string.manage_provider_protocol_openai),
      ModelProtocolType.CODEX_RESPONSES to stringResource(R.string.manage_provider_protocol_codex),
      ModelProtocolType.ANTHROPIC_MESSAGES to "Anthropic Messages",
    )
  val colors = MaterialTheme.colorScheme
  Box {
    TextButton(onClick = { open = true }, modifier = Modifier.widthIn(max = 184.dp)) {
      Text(
        options.firstOrNull { it.first == protocol }?.second ?: protocol.label,
        Modifier.weight(1f, fill = false),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.labelLarge,
      )
      Icon(
        FeatherIcons.ChevronDown,
        stringResource(R.string.ai_agent_provider_protocol),
        Modifier.padding(start = Spacing.xs).size(16.dp),
      )
    }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
      options.forEach { (option, name) ->
        DropdownMenuItem(
          text = { Text(name, color = if (protocol == option) colors.primary else colors.onSurface) },
          trailingIcon =
            if (protocol == option) {
              { Icon(FeatherIcons.Check, null, Modifier.size(18.dp), tint = colors.primary) }
            } else {
              null
            },
          onClick = {
            onSelect(option)
            open = false
          },
        )
      }
    }
  }
}

@Composable
private fun ProviderField(
  label: String,
  value: String,
  onValueChange: (String) -> Unit,
  placeholder: String,
  modifier: Modifier = Modifier,
  keyboardType: KeyboardType = KeyboardType.Text,
  next: FocusRequester? = null,
  error: String? = null,
  visualTransformation: VisualTransformation = VisualTransformation.None,
  trailingIcon: (@Composable () -> Unit)? = null,
) {
  val colors = MaterialTheme.colorScheme
  val focus = LocalFocusManager.current
  AppTextField(
    value = value,
    onValueChange = onValueChange,
    modifier = modifier.fillMaxWidth(),
    leadingIcon = {
      Text(
        label,
        Modifier.widthIn(min = 86.dp, max = 112.dp).padding(start = Spacing.lg, end = Spacing.xs),
        style = MaterialTheme.typography.bodyMedium,
        color = colors.onSurface,
      )
    },
    placeholderComposable = {
      Text(
        placeholder,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodyMedium,
        color = colors.onSurfaceVariant.copy(alpha = .74f),
      )
    },
    visualTransformation = visualTransformation,
    trailingIcon = trailingIcon,
    keyboardOptions =
      KeyboardOptions(
        keyboardType = keyboardType,
        imeAction = if (next == null) ImeAction.Done else ImeAction.Next,
      ),
    keyboardActions = KeyboardActions(onNext = { next?.requestFocus() }, onDone = { focus.clearFocus() }),
    colors = dialogTextFieldColors().copy(unfocusedIndicatorColor = Color.Transparent),
    isError = error != null,
    supportingText = error?.let { { Text(it) } },
  )
}

@Composable
private fun ProviderModelField(
  label: String,
  value: String,
  onChange: (String) -> Unit,
  catalog: List<String>,
  mainFocus: FocusRequester?,
  showError: Boolean,
) {
  val colors = MaterialTheme.colorScheme
  var open by remember(catalog) { mutableStateOf(false) }
  Box {
    ProviderField(
      label = label,
      value = value,
      onValueChange = onChange,
      placeholder =
        stringResource(
          if (mainFocus != null) {
            AppR.string.ws_provider_model_hint
          } else {
            AppR.string.ws_provider_follow_main
          },
        ),
      modifier = if (mainFocus != null) Modifier.focusRequester(mainFocus) else Modifier,
      error = if (showError) stringResource(R.string.manage_provider_main_required) else null,
      trailingIcon =
        if (catalog.isNotEmpty()) {
          {
            IconButton(onClick = { open = true }) {
              ExpandableChevronIcon(
                open,
                tint = colors.primary,
                contentDescription = stringResource(R.string.ai_agent_provider_pick_model),
              )
            }
          }
        } else {
          null
        },
    )
    DropdownMenu(
      expanded = open,
      onDismissRequest = { open = false },
      modifier = Modifier.heightIn(max = 280.dp),
    ) {
      catalog.forEach { candidate ->
        DropdownMenuItem(
          text = {
            Text(
              candidate,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              color = if (candidate == ContextSizeParser.stripSuffix(value)) colors.primary else colors.onSurface,
            )
          },
          onClick = {
            onChange(candidate)
            open = false
          },
        )
      }
    }
  }
  // 空槽位不能保存上下文后缀；有模型时整行可切换。
  if (ContextSizeParser.stripSuffix(value).isNotBlank()) {
    val checked = ContextSizeParser.parseFromModelId(value) == ONE_M_TOKENS
    Row(
      Modifier
        .fillMaxWidth()
        .toggleable(
          value = checked,
          role = Role.Checkbox,
          onValueChange = { onChange(with1mSuffix(value, it)) },
        ).heightIn(min = 48.dp)
        .padding(horizontal = Spacing.lg),
      horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Checkbox(checked = checked, onCheckedChange = null)
      Text(
        stringResource(R.string.manage_provider_1m_context),
        style = MaterialTheme.typography.bodyMedium,
        color = colors.onSurfaceVariant,
      )
    }
  }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun ProviderOptions(
  icon: ImageVector,
  title: String,
  summary: String,
  content: @Composable () -> Unit,
) {
  val focus = LocalFocusManager.current
  var expanded by remember { mutableStateOf(false) }
  val reveal = remember { BringIntoViewRequester() }
  Column(Modifier.bringIntoViewRequester(reveal)) {
    FormRow(icon, title, onClick = {
      focus.clearFocus()
      expanded = !expanded
    }) {
      val tint = MaterialTheme.colorScheme.onSurfaceVariant
      Text(summary, style = MaterialTheme.typography.bodySmall, color = tint)
      ExpandableChevronIcon(
        expanded,
        tint = tint,
        contentDescription = stringResource(if (expanded) AppR.string.ws_collapse else AppR.string.ws_expand),
      )
    }
    if (expanded) {
      content()
      LaunchedEffect(Unit) { reveal.bringIntoView() }
    }
  }
}

/** 把本地 ProviderProtocol 投影给 ProviderLogoIcon 用的 UI 协议枚举。 */
private fun ModelProtocolType.toUi(): ProviderProtocol =
  when (this) {
    ModelProtocolType.ANTHROPIC_MESSAGES -> ProviderProtocol.ANTHROPIC_MESSAGES
    ModelProtocolType.CODEX_RESPONSES -> ProviderProtocol.CODEX_RESPONSES
    else -> ProviderProtocol.OPENAI_COMPATIBLE
  }

/** 预设 → 管理页草稿（id 用预设 id，见 ManageProviderItem.draft 的说明）。 */
private fun com.tom.rv2ide.artificial.agent.ProviderPresets.Preset.toManageDraft(): ManageProviderItem =
  ManageProviderItem.draft(
    id = getId(),
    label = getLabel(),
    baseUrl = getBaseUrl(),
    apiKey = "",
    slots =
      listOf(
        getDefaultModel(),
        "",
        "",
        "",
      ),
    protocol = getProtocolType(),
  )
