/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.artificial.agent.manage

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tom.rv2ide.artificial.agent.ProviderConfig
import com.tom.rv2ide.artificial.agent.ProviderKeyPoolRegistry
import com.tom.rv2ide.artificial.agent.compose.compat.AppTextField
import com.tom.rv2ide.artificial.agent.compose.compat.SegmentedTabs
import com.tom.rv2ide.artificial.agent.compose.components.tools.AdaptiveModalBottomSheet
import com.tom.rv2ide.artificial.agent.compose.theme.AIEditorTheme
import com.tom.rv2ide.artificial.agent.compose.theme.AppThemePreset
import com.tom.rv2ide.artificial.agent.compose.theme.Spacing
import com.tom.rv2ide.resources.R
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowDown
import compose.icons.feathericons.ArrowUp
import compose.icons.feathericons.Check
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.Clipboard
import compose.icons.feathericons.Key
import compose.icons.feathericons.MoreVertical
import compose.icons.feathericons.Plus
import compose.icons.feathericons.RefreshCw
import compose.icons.feathericons.Trash2
import compose.icons.feathericons.Upload
import compose.icons.feathericons.X
import org.json.JSONArray

private data class RotationDraft(val enabled: Boolean, val codes: List<Int>, val strategy: String)

private val ManageProviderKey.usable get() = enabled && value.isNotBlank()

private fun List<ManageProviderKey>.primaryId(preferred: String): String =
    firstOrNull { it.id == preferred && it.usable }?.id ?: firstOrNull { it.usable }?.id.orEmpty()

/** 二级面板只提交到弹窗草稿；弹窗保存后才把结果交回服务商编辑页。 */
@Composable
internal fun ProviderMultiKeyDialog(
    providerId: String,
    providerName: String,
    initialKeys: List<ManageProviderKey>,
    initialActiveKeyId: String,
    initialRotationEnabled: Boolean,
    initialRotationStatusCodes: List<Int>,
    initialRotationStrategy: String,
    onDismiss: () -> Unit,
    onConfirm: (
        keys: List<ManageProviderKey>,
        activeKeyId: String,
        rotationEnabled: Boolean,
        rotationStatusCodes: List<Int>,
        rotationStrategy: String,
    ) -> Unit,
) {
  var keys by remember { mutableStateOf(initialKeys) }
  var activeId by remember { mutableStateOf(keys.primaryId(initialActiveKeyId)) }
  var rotation by remember {
    mutableStateOf(RotationDraft(initialRotationEnabled, initialRotationStatusCodes, initialRotationStrategy))
  }
  var editingIndex by remember { mutableStateOf<Int?>(null) }
  var editingRules by remember { mutableStateOf<RotationDraft?>(null) }
  var showBulk by remember { mutableStateOf(false) }
  var showExport by remember { mutableStateOf(false) }
  var visibleId by remember { mutableStateOf<String?>(null) }
  var notice by remember { mutableStateOf("") }
  var error by remember { mutableStateOf<Int?>(null) }
  val resources = LocalContext.current.resources
  val enabledCount = keys.count { it.usable }

  fun replaceKeys(updated: List<ManageProviderKey>, preferred: String = activeId) {
    keys = updated
    activeId = updated.primaryId(preferred)
    visibleId = null
    notice = ""
    error = null
  }

  fun save() {
    val trimmed = keys.map { it.copy(value = it.value.trim(), label = it.label.trim()) }
        .filterNot { it.value.isEmpty() && it.label.isEmpty() }
    error = when {
      trimmed.any { it.value.isEmpty() } -> R.string.ai_agent_provider_multi_key_blank_error
      trimmed.distinctBy { it.value }.size != trimmed.size -> R.string.ai_agent_provider_multi_key_duplicate_error
      else -> null
    }
    if (error == null) {
      onConfirm(trimmed, trimmed.primaryId(activeId), rotation.enabled, rotation.codes, rotation.strategy)
    }
  }

  AIEditorTheme(followHostFrame = false, presetOverride = AppThemePreset.DEFAULT) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    val card = if (dark) colors.surfaceContainer else colors.surfaceContainerLowest
    val divider = colors.outlineVariant.copy(alpha = .55f)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
      Surface(
          modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth(.92f)
              .heightIn(max = (LocalConfiguration.current.screenHeightDp * .87f).dp),
          shape = RoundedCornerShape(28.dp),
          color = if (dark) colors.surfaceContainerLow else colors.surface,
      ) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(44.dp).background(colors.primaryContainer, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center) {
              Icon(FeatherIcons.Key, null, tint = colors.onPrimaryContainer, modifier = Modifier.size(23.dp))
            }
            Column(Modifier.weight(1f)) {
              Text(stringResource(R.string.ai_agent_provider_multi_key_title),
                  style = MaterialTheme.typography.titleLarge, fontSize = 20.sp)
              Row(verticalAlignment = Alignment.CenterVertically) {
                if (providerName.isNotEmpty()) {
                  Text(providerName, Modifier.weight(1f, fill = false), maxLines = 1,
                      overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                      color = colors.onSurfaceVariant)
                  Text("  ·  ", color = colors.onSurfaceVariant)
                }
                Text(stringResource(R.string.ai_agent_provider_multi_key_summary, enabledCount, keys.size),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
              }
            }
            IconButton(onClick = { showExport = true }, enabled = keys.isNotEmpty()) {
              Icon(FeatherIcons.Upload, stringResource(R.string.ai_agent_provider_multi_key_export),
                  modifier = Modifier.size(20.dp))
            }
          }
          Spacer(Modifier.height(16.dp))
          LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth()) {
            if (keys.isEmpty()) {
              item {
                Text(stringResource(R.string.ai_agent_provider_multi_key_empty_hint),
                    modifier = Modifier.fillMaxWidth().background(card, RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
                        .padding(18.dp),
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
              }
            }
            itemsIndexed(keys, key = { _, item -> item.id }) { index, item ->
              KeyRow(
                  item = item,
                  index = index,
                  card = card,
                  selected = item.id == activeId,
                  visible = item.id == visibleId,
                  onPeek = { visibleId = if (visibleId == item.id) null else item.id },
                  onPick = { activeId = item.id },
                  onEdit = { visibleId = null; editingIndex = index },
              )
              HorizontalDivider(color = divider)
            }
            item {
              if (keys.isEmpty()) HorizontalDivider(color = divider)
              Row(
                  modifier = Modifier.fillMaxWidth().background(card, RoundedCornerShape(bottomStart = 18.dp, bottomEnd = 18.dp)),
                  verticalAlignment = Alignment.CenterVertically,
              ) {
                TextButton(onClick = { visibleId = null; editingIndex = keys.size }, modifier = Modifier.weight(1f)) {
                  Icon(FeatherIcons.Plus, null, Modifier.size(17.dp))
                  Text(stringResource(R.string.ai_agent_provider_multi_key_add), Modifier.padding(start = Spacing.xs))
                }
                VerticalDivider(Modifier.height(19.dp), color = divider)
                TextButton(onClick = { visibleId = null; showBulk = true }, modifier = Modifier.weight(1f)) {
                  Icon(FeatherIcons.Clipboard, null, Modifier.size(17.dp))
                  Text(stringResource(R.string.ai_agent_provider_multi_key_batch), Modifier.padding(start = Spacing.xs))
                }
              }
              Spacer(Modifier.height(14.dp))
              RotationRow(
                  rotation = rotation,
                  onOpen = { editingRules = rotation },
                  onCheckedChange = { enabled ->
                    if (enabled) editingRules = rotation.copy(enabled = true)
                    else rotation = rotation.copy(enabled = false)
                  },
              )
            }
          }
          val warning = error ?: when {
            keys.isNotEmpty() && enabledCount == 0 -> R.string.ai_agent_provider_multi_key_all_disabled
            rotation.enabled && enabledCount < 2 -> R.string.ai_agent_provider_key_rotation_need_two
            else -> null
          }
          if (warning != null || notice.isNotEmpty()) {
            Text(if (warning != null) stringResource(warning) else notice,
                modifier = Modifier.padding(top = Spacing.sm), style = MaterialTheme.typography.bodySmall,
                color = if (warning != null) colors.error else colors.onSurfaceVariant)
          }
          Row(
              modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
              horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
              verticalAlignment = Alignment.CenterVertically,
          ) {
            TextButton(onClick = onDismiss) {
              Text(stringResource(R.string.common_cancel), color = colors.onSurfaceVariant)
            }
            Button(onClick = ::save, modifier = Modifier.widthIn(min = 102.dp).heightIn(min = 44.dp)) {
              Text(stringResource(R.string.ai_agent_provider_save))
            }
          }
        }
      }
    }

    editingIndex?.let { index ->
      KeyEditorSheet(
          providerId = providerId,
          keys = keys,
          index = index,
          primary = keys.getOrNull(index)?.id == activeId,
          onDismiss = { editingIndex = null },
          onDelete = {
            replaceKeys(keys.toMutableList().apply { removeAt(index) })
            editingIndex = null
          },
          onSave = { key, position, makePrimary ->
            val updated = keys.toMutableList()
            if (index < keys.size) updated.removeAt(index)
            updated.add(position, key)
            replaceKeys(updated, if (makePrimary) key.id else activeId)
            editingIndex = null
          },
      )
    }
    editingRules?.let { draft ->
      RotationSheet(draft, onDismiss = { editingRules = null }) {
        rotation = it
        editingRules = null
      }
    }
    if (showBulk) {
      BulkKeySheet(keys, onDismiss = { showBulk = false }) { added, skipped ->
        replaceKeys(keys + added)
        notice = resources.getString(R.string.ai_agent_provider_multi_key_batch_result, added.size, skipped)
        showBulk = false
      }
    }
    if (showExport) {
      val context = LocalContext.current
      val title = stringResource(R.string.ai_agent_provider_multi_key_export)
      AlertDialog(
          onDismissRequest = { showExport = false },
          title = { Text(title) },
          text = { Text(stringResource(R.string.ai_agent_provider_multi_key_export_confirm, keys.size)) },
          confirmButton = {
            TextButton(onClick = {
              val array = JSONArray()
              keys.forEach { array.put(it.toProviderKey().toJson()) }
              val clip = ClipData.newPlainText(title, array.toString())
              clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
              }
              (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
              notice = resources.getString(R.string.ai_agent_provider_multi_key_export_done, keys.size)
              showExport = false
            }) { Text(stringResource(R.string.common_copy)) }
          },
          dismissButton = {
            TextButton(onClick = { showExport = false }) { Text(stringResource(R.string.common_cancel)) }
          },
      )
    }
  }
}

@Composable
internal fun KeyVisibilityButton(visible: Boolean, onClick: () -> Unit) {
  IconButton(onClick = onClick) {
    Icon(
        if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
        stringResource(if (visible) R.string.ai_agent_provider_api_key_hide else R.string.ai_agent_provider_api_key_show),
        modifier = Modifier.size(20.dp),
    )
  }
}

@Composable
private fun KeyRow(
    item: ManageProviderKey,
    index: Int,
    card: Color,
    selected: Boolean,
    visible: Boolean,
    onPeek: () -> Unit,
    onPick: () -> Unit,
    onEdit: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val radius = if (index == 0) 18.dp else 0.dp
  val name = item.label.ifBlank { stringResource(R.string.ai_agent_provider_multi_key_number, index + 1) }
  val badge = when {
    selected -> R.string.ai_agent_provider_multi_key_primary
    !item.enabled -> R.string.ai_agent_provider_multi_key_disabled
    else -> null
  }
  Row(
      modifier = Modifier.fillMaxWidth().background(
          if (selected) lerp(card, colors.primary, .09f) else card,
          RoundedCornerShape(topStart = radius, topEnd = radius)),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Row(
        modifier = Modifier.weight(1f).then(
            if (item.usable) Modifier.selectable(selected, role = Role.RadioButton, onClick = onPick)
            else Modifier.clickable(onClick = onEdit))
            .heightIn(min = 74.dp).padding(start = 13.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
      Box(
          modifier = Modifier.size(19.dp).then(
              if (selected) Modifier.background(colors.primary, CircleShape)
              else Modifier.border(1.5.dp, colors.outlineVariant, CircleShape)),
          contentAlignment = Alignment.Center,
      ) {
        if (selected) Icon(FeatherIcons.Check, null, Modifier.size(15.dp), tint = colors.onPrimary)
      }
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(name, modifier = Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMedium,
              fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
              color = if (item.enabled) colors.onSurface else colors.onSurfaceVariant.copy(alpha = .7f))
          if (badge != null) {
            Text(stringResource(badge),
                modifier = Modifier.background(if (selected) colors.primaryContainer else colors.surfaceContainerLow,
                    RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold,
                color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant)
          }
        }
        val masked = when {
          item.value.isBlank() -> "—"
          item.value.length <= 8 -> "••••••••"
          else -> (if (item.value.startsWith("sk-")) "sk-" else "") + "••••••••" + item.value.takeLast(4)
        }
        Text(if (visible) item.value else masked, fontFamily = FontFamily.Monospace,
            fontSize = 13.sp, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
            maxLines = if (visible) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
      }
    }
    KeyVisibilityButton(visible, onPeek)
    IconButton(onClick = onEdit) {
      Icon(FeatherIcons.MoreVertical, stringResource(R.string.ai_agent_provider_multi_key_manage_item, name),
          modifier = Modifier.size(19.dp), tint = colors.onSurfaceVariant)
    }
  }
}

@Composable
private fun RotationRow(rotation: RotationDraft, onOpen: () -> Unit, onCheckedChange: (Boolean) -> Unit) {
  val colors = MaterialTheme.colorScheme
  val strategy = stringResource(if (rotation.strategy == ProviderConfig.ROTATION_STRATEGY_ROUND_ROBIN)
      R.string.ai_agent_provider_key_rotation_strategy_round_robin else R.string.ai_agent_provider_key_rotation_strategy_sticky)
  Surface(
      color = if (rotation.enabled) lerp(colors.surface, colors.primary, .1f) else colors.surfaceContainer,
      border = if (rotation.enabled) BorderStroke(1.dp, colors.primary.copy(alpha = .5f)) else null,
      shape = RoundedCornerShape(17.dp),
  ) {
    Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
      Row(
          modifier = Modifier.weight(1f).clickable(onClick = onOpen).heightIn(min = 69.dp).padding(12.dp),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(FeatherIcons.RefreshCw, null, Modifier.size(19.dp))
        Column(Modifier.weight(1f)) {
          Text(stringResource(R.string.ai_agent_provider_key_rotation_enabled),
              style = MaterialTheme.typography.titleMedium, fontSize = 15.sp)
          Text(if (rotation.enabled) stringResource(R.string.ai_agent_provider_key_rotation_summary, strategy, rotation.codes.size)
              else stringResource(R.string.ai_agent_provider_key_rotation_disabled_hint),
              style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        if (rotation.enabled) Icon(FeatherIcons.ChevronRight, null, Modifier.size(16.dp))
      }
      Switch(checked = rotation.enabled, onCheckedChange = onCheckedChange)
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun KeySheet(
    title: String,
    onDismiss: () -> Unit,
    confirm: String,
    onConfirm: () -> Unit,
    content: @Composable () -> Unit,
) {
  AdaptiveModalBottomSheet(
      onDismissRequest = onDismiss,
      sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
  ) {
    Column(
        Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
            .padding(start = 18.dp, end = 18.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontSize = 18.sp)
        IconButton(onClick = onDismiss) {
          Icon(FeatherIcons.X, stringResource(R.string.common_close), Modifier.size(20.dp))
        }
      }
      content()
      Button(onClick = onConfirm, modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp),
          shape = RoundedCornerShape(14.dp)) { Text(confirm) }
    }
  }
}

@Composable
private fun KeyEditorSheet(
    providerId: String,
    keys: List<ManageProviderKey>,
    index: Int,
    primary: Boolean,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
    onSave: (ManageProviderKey, Int, Boolean) -> Unit,
) {
  val creating = index == keys.size
  var item by remember { mutableStateOf(keys.getOrNull(index) ?: ManageProviderKey.draft()) }
  var position by remember { mutableStateOf(index) }
  var visible by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<Int?>(null) }
  var confirmDelete by remember { mutableStateOf(false) }
  val usage = remember { ProviderKeyPoolRegistry.peek(providerId)?.usageSnapshot()?.get(item.id) }
  val colors = MaterialTheme.colorScheme
  fun apply(makePrimary: Boolean) {
    val updated = item.copy(value = item.value.trim(), label = item.label.trim())
    error = when {
      updated.value.isEmpty() -> R.string.ai_agent_provider_multi_key_blank_error
      keys.any { it.id != updated.id && it.value.trim() == updated.value } -> R.string.ai_agent_provider_multi_key_duplicate_error
      else -> null
    }
    if (error == null) onSave(updated, position, makePrimary)
  }
  KeySheet(
      title = stringResource(if (creating) R.string.ai_agent_provider_multi_key_add else R.string.ai_agent_provider_multi_key_edit),
      onDismiss = onDismiss,
      confirm = stringResource(if (creating) R.string.ai_agent_provider_multi_key_add else R.string.common_ok),
      onConfirm = { apply(false) },
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(stringResource(R.string.ai_agent_provider_multi_key_enabled), Modifier.weight(1f))
      Switch(checked = item.enabled, onCheckedChange = { item = item.copy(enabled = it) })
    }
    AppTextField(value = item.label, onValueChange = { item = item.copy(label = it) },
        label = stringResource(R.string.ai_agent_provider_multi_key_label))
    AppTextField(
        value = item.value,
        onValueChange = { item = item.copy(value = it); error = null },
        label = stringResource(R.string.ai_agent_provider_api_key),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = { KeyVisibilityButton(visible) { visible = !visible } },
        isError = error != null,
        supportingText = error?.let { id -> { Text(stringResource(id)) } },
    )
    if (!creating) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
          Text(stringResource(R.string.ai_agent_provider_multi_key_position, position + 1, keys.size),
              style = MaterialTheme.typography.bodyMedium)
          Text(if (usage != null && usage.lastUsedAtMs > 0)
              stringResource(R.string.ai_agent_provider_key_usage, usage.successes, usage.failures)
              else stringResource(R.string.ai_agent_provider_key_never_used),
              style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        IconButton(onClick = { position-- }, enabled = position > 0) {
          Icon(FeatherIcons.ArrowUp, stringResource(R.string.ai_agent_provider_multi_key_move_up), Modifier.size(20.dp))
        }
        IconButton(onClick = { position++ }, enabled = position < keys.lastIndex) {
          Icon(FeatherIcons.ArrowDown, stringResource(R.string.ai_agent_provider_multi_key_move_down), Modifier.size(20.dp))
        }
        IconButton(onClick = { confirmDelete = true }) {
          Icon(FeatherIcons.Trash2, stringResource(R.string.ai_agent_provider_multi_key_delete), Modifier.size(20.dp), tint = colors.error)
        }
      }
    }
    if (!primary && item.usable && keys.isNotEmpty()) {
      TextButton(onClick = { apply(true) }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.ai_agent_provider_multi_key_set_primary))
      }
    }
  }
  if (confirmDelete) {
    val name = keys[index].label.ifBlank { stringResource(R.string.ai_agent_provider_multi_key_number, index + 1) }
    AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text(stringResource(R.string.ai_agent_provider_multi_key_delete)) },
        text = { Text(stringResource(R.string.msg_confirm_delete, name)) },
        confirmButton = {
          TextButton(onClick = onDelete) { Text(stringResource(R.string.common_delete), color = colors.error) }
        },
        dismissButton = {
          TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.common_cancel)) }
        },
    )
  }
}

@Composable
private fun RotationSheet(initial: RotationDraft, onDismiss: () -> Unit, onSave: (RotationDraft) -> Unit) {
  var enabled by remember { mutableStateOf(initial.enabled) }
  var roundRobin by remember { mutableStateOf(initial.strategy == ProviderConfig.ROTATION_STRATEGY_ROUND_ROBIN) }
  var text by remember { mutableStateOf(initial.codes.joinToString(", ")) }
  var invalid by remember { mutableStateOf(false) }
  KeySheet(
      title = stringResource(R.string.ai_agent_provider_key_rotation_rules),
      onDismiss = onDismiss,
      confirm = stringResource(R.string.common_ok),
      onConfirm = {
        val codes = ProviderKeyBulkParser.parseStatusCodes(text)
        if (enabled && codes.isNullOrEmpty()) {
          invalid = true
        } else {
          val strategy = if (roundRobin) ProviderConfig.ROTATION_STRATEGY_ROUND_ROBIN else ProviderConfig.ROTATION_STRATEGY_STICKY
          onSave(RotationDraft(enabled, codes?.takeIf { it.isNotEmpty() } ?: initial.codes, strategy))
        }
      },
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(stringResource(R.string.ai_agent_provider_key_rotation_enabled), Modifier.weight(1f))
      Switch(checked = enabled, onCheckedChange = { enabled = it })
    }
    if (enabled) {
      Text(stringResource(R.string.ai_agent_provider_key_rotation_strategy), style = MaterialTheme.typography.titleSmall)
      SegmentedTabs(
          selected = if (roundRobin) 1 else 0,
          labels = listOf(stringResource(R.string.ai_agent_provider_key_rotation_strategy_sticky),
              stringResource(R.string.ai_agent_provider_key_rotation_strategy_round_robin)),
          onSelect = { roundRobin = it == 1 },
      )
      Text(stringResource(if (roundRobin) R.string.ai_agent_provider_key_rotation_round_hint
          else R.string.ai_agent_provider_key_rotation_sticky_hint),
          style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      AppTextField(
          value = text,
          onValueChange = { text = it; invalid = false },
          label = stringResource(R.string.ai_agent_provider_key_rotation_codes),
          isError = invalid,
          supportingText = {
            Text(stringResource(if (invalid) R.string.ai_agent_provider_key_rotation_codes_invalid
                else R.string.ai_agent_provider_key_rotation_codes_hint))
          },
      )
      TextButton(onClick = {
        text = ProviderConfig.DEFAULT_ROTATION_STATUS_CODES.joinToString(", ")
        invalid = false
      }) { Text(stringResource(R.string.ai_agent_provider_key_rotation_reset)) }
    } else {
      Text(stringResource(R.string.ai_agent_provider_key_rotation_disabled_hint),
          style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

@Composable
private fun BulkKeySheet(
    keys: List<ManageProviderKey>,
    onDismiss: () -> Unit,
    onAdd: (List<ManageProviderKey>, Int) -> Unit,
) {
  var text by remember { mutableStateOf("") }
  var invalid by remember { mutableStateOf(false) }
  KeySheet(
      title = stringResource(R.string.ai_agent_provider_multi_key_batch_title),
      onDismiss = onDismiss,
      confirm = stringResource(R.string.ai_agent_provider_multi_key_add),
      onConfirm = {
        val result = ProviderKeyBulkParser.parse(text)
        val seen = keys.mapTo(mutableSetOf()) { it.value.trim() }
        val added = result.entries.filter { seen.add(it.value) }.map {
          ManageProviderKey.draft(it.value, it.label).copy(enabled = it.enabled)
        }
        if (added.isEmpty()) invalid = true
        else onAdd(added, result.skippedLines.size + result.entries.size - added.size)
      },
  ) {
    AppTextField(
        value = text,
        onValueChange = { text = it; invalid = false },
        label = stringResource(R.string.ai_agent_provider_multi_key_batch),
        singleLine = false,
        minLines = 5,
        maxLines = 9,
        isError = invalid,
        supportingText = {
          Text(stringResource(if (invalid) R.string.ai_agent_provider_multi_key_batch_empty
              else R.string.ai_agent_provider_multi_key_batch_hint))
        },
    )
  }
}
