package com.tom.rv2ide.artificial.agent.localmodel

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tom.rv2ide.R
import com.tom.rv2ide.ai.protocol.ModelCancellationToken
import com.tom.rv2ide.artificial.agent.compose.components.independent.SettingsGroup
import com.tom.rv2ide.artificial.agent.compose.theme.Spacing
import com.tom.rv2ide.artificial.agent.manage.ideThemeColor
import com.tom.rv2ide.services.localmodel.LocalModelManager
import com.tom.rv2ide.services.localmodel.assets.LocalModelAsset
import com.tom.rv2ide.services.localmodel.assets.LocalModelHub
import com.tom.rv2ide.services.localmodel.preflight.LocalModelPreflight
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/** 状态留在管理页，进入安装确认、模型详情或外接页不会丢掉搜索结果。 */
internal class LocalModelDiscoveryState(private val manager: LocalModelManager, private val scope: CoroutineScope) {
  var site by mutableStateOf(LocalModelHub.Site.HF)
  var query by mutableStateOf("")
  private var submitted = ""
  var repos by mutableStateOf(emptyList<LocalModelHub.Repo>())
  var next by mutableStateOf<String?>(null)
  var loading by mutableStateOf(false)
  var error by mutableStateOf<String?>(null)
  var searched by mutableStateOf(false)
  var onlyFits by mutableStateOf(true)
  var scale by mutableStateOf(0)
  var resource by mutableStateOf(0)
  var repo by mutableStateOf<LocalModelHub.Repo?>(null)
  var files by mutableStateOf(emptyList<LocalModelHub.ModelFile>())
  var filesLoading by mutableStateOf(false)
  var fileError by mutableStateOf<String?>(null)
  var checking by mutableStateOf<String?>(null)
  var prepared by mutableStateOf(emptyMap<String, LocalModelAsset>())
  private var job: Job? = null
  private var detailJob: Job? = null
  private var searchGeneration = 0
  private var detailGeneration = 0

  fun search(reset: Boolean) {
    val generation = ++searchGeneration
    job?.cancel()
    if (reset) { submitted = query.trim(); repos = emptyList(); next = null }
    val selectedSite = site
    val term = submitted
    val cursor = next
    searched = true; loading = true; error = null
    job = scope.launch {
      try {
        val page = hubIo { manager.hub.search(selectedSite, term, cursor, it) }
        if (generation != searchGeneration) return@launch
        repos = (repos + page.repos).distinctBy { it.id }
        next = page.next
      } catch (e: CancellationException) { throw e }
      catch (e: Exception) { if (generation == searchGeneration) error = safeMessage(e) }
      finally { if (generation == searchGeneration) loading = false }
    }
  }

  fun open(repo: LocalModelHub.Repo) {
    val generation = ++detailGeneration
    detailJob?.cancel()
    this.repo = repo; files = emptyList(); prepared = emptyMap(); checking = null
    filesLoading = true; fileError = null
    detailJob = scope.launch {
      try {
        val result = hubIo { manager.hub.files(repo, it) }
        if (generation == detailGeneration) files = result
      }
      catch (e: CancellationException) { throw e }
      catch (e: Exception) { if (generation == detailGeneration) fileError = safeMessage(e) }
      finally { if (generation == detailGeneration) filesLoading = false }
    }
  }

  fun close() { detailGeneration++; detailJob?.cancel(); repo = null; checking = null; fileError = null }

  fun prepare(file: LocalModelHub.ModelFile) {
    if (checking != null) return
    val generation = ++detailGeneration
    checking = file.sha256; fileError = null
    detailJob = scope.launch {
      try {
        val asset = hubIo { token ->
          manager.catalog.models.firstOrNull { it.target.sha256 == file.sha256 } ?: manager.hub.prepare(file, token)
        }
        if (generation == detailGeneration) prepared = prepared + (file.sha256 to asset)
      } catch (e: CancellationException) { throw e }
      catch (e: Exception) { if (generation == detailGeneration) fileError = safeMessage(e) }
      finally { if (generation == detailGeneration) checking = null }
    }
  }

  fun resetFilters() { onlyFits = true; scale = 0; resource = 0 }

  fun matches(it: LocalModelHub.Repo, device: LocalModelPreflight.Device): Boolean {
    val state = estimate(it, device)
    if (onlyFits && state !in 1..2) return false
    if (resource != 0 && resource != state) return false
    return when (scale) {
      1 -> it.parameters in 1..1_000_000_000L
      2 -> it.parameters in 1_000_000_001..4_000_000_000L
      3 -> it.parameters in 4_000_000_001..8_000_000_000L
      4 -> it.parameters > 8_000_000_000L
      5 -> it.parameters == 0L
      else -> true
    }
  }

  companion object {
    // 仅用于列表筛选，不作为安装或启动许可；安装前按 GGUF 结构做真实预检。
    fun estimate(repo: LocalModelHub.Repo, device: LocalModelPreflight.Device): Int {
      if (repo.parameters == 0L) return 4
      val bytes = repo.parameters * 0.63
      val ram = bytes + (1536L shl 20)
      return when {
        !device.arm64 || ram > device.totalRam || bytes + (256L shl 20) > device.availableDisk -> 3
        device.lowMemory || ram > device.availableRam -> 2
        else -> 1
      }
    }
    private fun safeMessage(e: Exception): String = (e as? java.io.IOException)?.message
        ?.takeIf { it.length < 180 && !it.contains("https:") && !it.contains('/') && !it.contains('\\') }
        ?: "无法读取社区模型，请重试或更换来源。"
  }
}

private suspend fun <T> hubIo(block: (ModelCancellationToken) -> T): T = suspendCancellableCoroutine { continuation ->
  val token = ModelCancellationToken()
  continuation.invokeOnCancellation {
    Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable { runCatching { token.cancel() } })
  }
  Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable {
    continuation.resumeWith(runCatching { block(token) })
  })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LocalModelDiscovery(state: LocalModelDiscoveryState, device: LocalModelPreflight.Device,
    manager: LocalModelManager, busy: Boolean, onInstall: (LocalModelAsset) -> Unit) {
  val context = LocalContext.current
  val card = ideThemeColor(R.attr.colorSurfaceContainer)
  val maximum = minOf(480, LocalConfiguration.current.screenHeightDp / 2).coerceAtLeast(160).dp
  val listState = rememberLazyListState()
  val keyboard = LocalSoftwareKeyboardController.current
  LaunchedEffect(state.scale, state.resource, state.onlyFits, state.site) { listState.scrollToItem(0) }
  val repo = state.repo
  if (repo != null) {
    Text(repo.id, style = MaterialTheme.typography.titleMedium)
    HubDetail("${repo.site.label} · ${repo.license.ifBlank { context.getString(R.string.acs_hub_unknown_license) }}")
    HubDetail(stringResource(R.string.acs_hub_file_hint))
    if (state.filesLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
    state.fileError?.let { HubError(it) { if (state.files.isEmpty()) state.open(repo) else state.fileError = null } }
    if (!state.filesLoading && state.files.isEmpty() && state.fileError == null) HubDetail(stringResource(R.string.acs_hub_no_files))
    for (file in state.files) {
      val asset = state.prepared[file.sha256]
      val assessment = asset?.let { LocalModelPreflight.assess(it, device, manager.files.remaining(it),
          if (manager.apt.hasRuntimeCandidate()) 0 else manager.apt.downloadBytes + (64L shl 20)) }
      SettingsGroup(color = card) {
        Column(Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
          Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(file.quantization, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text(Formatter.formatFileSize(context, file.bytes), style = MaterialTheme.typography.bodyMedium)
          }
          HubDetail(file.path)
          HubDetail("${file.revision.take(10)} · SHA-256 ${file.sha256.take(12)}…")
          if (assessment != null) {
            HubDetail(stringResource(R.string.acs_local_ram_needed, Formatter.formatFileSize(context, assessment.requiredRam)))
            HubDetail(stringResource(R.string.acs_local_disk_needed, Formatter.formatFileSize(context, assessment.modelBytesLeft),
                Formatter.formatFileSize(context, assessment.requiredDisk)))
            assessment.installBlock?.let { HubDetail(stringResource(it.messageRes)) }
            if (assessment.installBlock == null && assessment.startBlock == LocalModelPreflight.Block.AVAILABLE_RAM)
              HubDetail(stringResource(R.string.acs_local_ram_wait))
            Button(enabled = !busy && state.checking == null && assessment.installBlock == null,
                onClick = { onInstall(checkNotNull(asset)) }) { Text(stringResource(R.string.acs_local_install)) }
          } else {
            Button(enabled = !busy && state.checking == null, onClick = { state.prepare(file) }) {
              Text(stringResource(if (state.checking == file.sha256) R.string.acs_hub_inspecting else R.string.acs_hub_inspect))
            }
          }
        }
      }
    }
    return
  }
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
    for (site in LocalModelHub.Site.entries) {
      FilterChip(selected = state.site == site, modifier = Modifier.weight(1f),
          onClick = { if (state.site != site) { state.site = site; state.search(true) } },
          label = { Text(if (site == LocalModelHub.Site.HF) site.label else stringResource(R.string.acs_hub_modelscope)) })
    }
  }
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
    OutlinedTextField(state.query, { state.query = it.take(180) }, Modifier.weight(1f), singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); state.search(true) }),
        label = { Text(stringResource(R.string.acs_hub_search_hint)) })
    Button(onClick = { keyboard?.hide(); state.search(true) }) { Text(stringResource(R.string.acs_hub_search)) }
  }
  HubDetail(stringResource(R.string.acs_hub_hint))
  Row(Modifier.fillMaxWidth().clickable {
    state.onlyFits = !state.onlyFits
    if (state.onlyFits) { if (state.scale == 5) state.scale = 0; if (state.resource >= 3) state.resource = 0 }
  }, verticalAlignment = Alignment.CenterVertically) {
    Checkbox(checked = state.onlyFits, onCheckedChange = null)
    Text(stringResource(R.string.acs_hub_only_fits), style = MaterialTheme.typography.bodySmall)
  }
  var expanded by remember { mutableStateOf(0) }
  val scales = listOf(R.string.acs_hub_all_sizes, R.string.acs_hub_small, R.string.acs_hub_medium,
      R.string.acs_hub_large, R.string.acs_hub_xl, R.string.acs_hub_size_unknown)
  val resources = listOf(R.string.acs_hub_all_states, R.string.acs_hub_fits, R.string.acs_hub_wait,
      R.string.acs_hub_unfit, R.string.acs_hub_size_unknown)
  Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
    Column(Modifier.weight(1f)) {
      HubDetail(stringResource(R.string.acs_hub_scale))
      OutlinedButton(onClick = { expanded = if (expanded == 1) 0 else 1 }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(scales[state.scale]))
      }
    }
    Column(Modifier.weight(1f)) {
      HubDetail(stringResource(R.string.acs_hub_resource))
      OutlinedButton(onClick = { expanded = if (expanded == 2) 0 else 2 }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(resources[state.resource]))
      }
    }
  }
  if (expanded != 0) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
      val options = if (expanded == 1) scales else resources
      for ((index, text) in options.withIndex()) {
        FilterChip(selected = index == if (expanded == 1) state.scale else state.resource,
            onClick = {
              if (expanded == 1) state.scale = index else state.resource = index
              if (state.scale == 5 || state.resource >= 3) state.onlyFits = false
              expanded = 0
            }, label = { Text(stringResource(text)) })
      }
    }
  }
  val visible = state.repos.filter { state.matches(it, device) }
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text(stringResource(R.string.acs_hub_count, visible.size, state.repos.size), Modifier.weight(1f),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    TextButton(onClick = { state.resetFilters(); expanded = 0 }) { Text(stringResource(R.string.acs_hub_reset)) }
  }
  LazyColumn(Modifier.fillMaxWidth().heightIn(max = maximum), state = listState,
      verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
    items(visible, key = { "${it.site}:${it.id}" }) { item ->
      SettingsGroup(modifier = Modifier.clickable { state.open(item) }, color = card) {
        Column(Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
          Text(item.id.substringAfter('/'), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
          HubDetail(listOf(item.id.substringBefore('/'), LocalModelHub.parameterLabel(item.parameters),
              stringResource(R.string.acs_hub_downloads, item.downloads), item.license).filter { it.isNotBlank() }.joinToString(" · "))
          Text(stringResource(resources[LocalModelDiscoveryState.estimate(item, device)]),
              style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
      }
    }
    if (state.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
    else if (state.error != null) item { HubError(checkNotNull(state.error)) { state.search(false) } }
    else if (visible.isEmpty()) item { HubDetail(stringResource(R.string.acs_hub_empty)) }
  }
  HubDetail(stringResource(R.string.acs_hub_filter_hint))
  if (state.next != null && !state.loading && state.error == null)
    OutlinedButton(onClick = { state.search(false) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.acs_hub_more)) }
}

@Composable
private fun HubDetail(text: String) { Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
@Composable
private fun HubError(text: String, retry: () -> Unit) {
  Column { Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = retry) { Text(stringResource(R.string.acs_hub_retry)) } }
}
