package com.tom.rv2ide.artificial.agent.localmodel

import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.PreferenceManager
import com.tom.rv2ide.R
import com.tom.rv2ide.activities.TerminalActivity
import com.tom.rv2ide.ai.protocol.ModelCancellationToken
import com.tom.rv2ide.artificial.agent.AssistantModelPicker
import com.tom.rv2ide.artificial.agent.ContextSizeParser
import com.tom.rv2ide.artificial.agent.ProviderConfigStore
import com.tom.rv2ide.artificial.agent.compose.components.independent.SettingsGroup
import com.tom.rv2ide.artificial.agent.compose.components.independent.SettingsRow
import com.tom.rv2ide.artificial.agent.compose.theme.Spacing
import com.tom.rv2ide.artificial.agent.manage.ManageBottomBar
import com.tom.rv2ide.artificial.agent.manage.ManageChangeSignal
import com.tom.rv2ide.artificial.agent.manage.ManagePage
import com.tom.rv2ide.artificial.agent.manage.ManageProviderItem
import com.tom.rv2ide.artificial.agent.manage.ProviderEditPage
import com.tom.rv2ide.artificial.agent.manage.fetchProviderModels
import com.tom.rv2ide.artificial.agent.manage.ideThemeColor
import com.tom.rv2ide.services.localmodel.LocalModelManager
import com.tom.rv2ide.services.localmodel.LocalModelManager.Stage
import com.tom.rv2ide.services.localmodel.assets.LocalModelAsset
import com.tom.rv2ide.services.localmodel.assets.LocalModelFormat
import com.tom.rv2ide.services.localmodel.contract.LocalModelEndpoint.PROVIDER_ID
import com.tom.rv2ide.services.localmodel.contract.LocalModelRunTarget
import com.tom.rv2ide.services.localmodel.install.LocalModelApt
import com.tom.rv2ide.services.localmodel.label
import com.tom.rv2ide.services.localmodel.preflight.LocalModelPreflight
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class ModelRow(
    val asset: LocalModelAsset,
    val installed: Boolean,
    val assessment: LocalModelPreflight.Assessment,
    val speed: Pair<Double, Int>?,
)

/** openCl 为 null 表示系统没有 OpenCL 库，不显示开关。 */
private data class Catalog(val device: LocalModelPreflight.Device, val rows: List<ModelRow>, val openCl: Boolean? = null)

private fun loadCatalog(context: Context, manager: LocalModelManager): Catalog {
  val device = LocalModelPreflight.device(context)
  val runtimeSpace = if (manager.apt.hasRuntimeCandidate()) 0L else manager.apt.downloadBytes + 64L * 1024 * 1024
  val openCl = if (LocalModelPreflight.hasOpenCl()) manager.openCl else null
  return Catalog(device, openCl = openCl, rows = manager.catalog.models.map { asset ->
    val left = manager.files.remaining(asset)
    val space = if (asset.format == LocalModelFormat.EDGE0) 0L else runtimeSpace
    ModelRow(asset, manager.files.installed(asset), LocalModelPreflight.assess(asset, device, left, space),
        manager.measuredSeconds(asset.target, device.threads))
  })
}

private data class Confirmation(val title: String, val detail: String, val button: Int, val run: suspend () -> Unit)

/** 页面只持有表单、确认和测速；已提交的安装、启动由前台服务继续执行。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LocalModelPanel(onBack: () -> Unit) {
  val context = LocalContext.current
  val manager = remember { LocalModelManager.get(context) }
  val selection = remember { LocalModelSelection.get(context) }
  val status by manager.status.collectAsState()
  val selected by selection.changes.collectAsState()
  val scope = rememberCoroutineScope()
  val discovery = remember { LocalModelDiscoveryState(manager, scope) }
  var tab by rememberSaveable { mutableIntStateOf(0) }
  var showBuiltins by rememberSaveable { mutableStateOf(false) }
  val mineScroll = rememberScrollState()
  val discoverScroll = rememberScrollState()
  val detailScroll = rememberScrollState()
  val externalScroll = rememberScrollState()
  val scroll = when { discovery.repo != null -> detailScroll; tab == 1 -> discoverScroll; tab == 2 -> externalScroll; else -> mineScroll }
  LaunchedEffect(discovery.repo) { if (discovery.repo != null) detailScroll.scrollTo(0) }
  val lifecycleOwner = LocalLifecycleOwner.current
  var connecting by rememberSaveable { mutableStateOf(false) }
  var confirmation by remember { mutableStateOf<Confirmation?>(null) }
  var catalog by remember { mutableStateOf<Catalog?>(null) }
  var revision by remember { mutableIntStateOf(0) }
  var error by remember { mutableStateOf<Int?>(null) }
  var busy by remember { mutableStateOf(false) }
  var measurement by remember { mutableStateOf<ModelCancellationToken?>(null) }

  DisposableEffect(manager) {
    onDispose {
      measurement?.let { token ->
        Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable { token.cancel() })
      }
    }
  }
  // 返回前台时重查磁盘和内存，不随每个下载进度事件扫描文件。
  LaunchedEffect(lifecycleOwner, status.stage, status.runTarget, revision, connecting) {
    if (connecting) return@LaunchedEffect
    lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      try {
        catalog = withContext(Dispatchers.IO) { loadCatalog(context, manager) }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        error = R.string.acs_local_failed
      }
    }
  }

  fun dispatch(action: suspend () -> Unit) {
    if (busy) return
    busy = true
    error = null
    scope.launch {
      try {
        action()
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        error = R.string.acs_local_failed
      } finally {
        busy = false
      }
    }
  }

  fun bytes(value: Long) = Formatter.formatFileSize(context, value)
  fun start(asset: LocalModelAsset, install: Boolean) = dispatch {
    // Edge0 运行时随 APK 分发，不依赖 ACS 终端底座。
    if (asset.format != LocalModelFormat.EDGE0) {
      when (withContext(Dispatchers.IO) { manager.apt.prefixState() }) {
        LocalModelApt.PrefixState.EMPTY -> {
          confirmation = Confirmation(asset.name, context.getString(R.string.acs_local_setup_explain),
              R.string.acs_local_setup_terminal) {
            if (withContext(Dispatchers.IO) { manager.apt.prefixState() } == LocalModelApt.PrefixState.EMPTY) {
              context.startActivity(Intent(context, TerminalActivity::class.java))
            } else error = R.string.acs_local_setup_damaged
          }
          return@dispatch
        }
        LocalModelApt.PrefixState.DAMAGED -> { error = R.string.acs_local_setup_damaged; return@dispatch }
        LocalModelApt.PrefixState.READY -> Unit
      }
    }
    val current = manager.status.value
    val previous = current.runTarget?.takeIf { current.stage.active && it.model != asset.target }
    val metered = install && manager.isMetered()
    val launch: suspend () -> Unit = {
      val registered = withContext(Dispatchers.IO) {
        if (asset.community != null) manager.catalog.register(asset) else asset
      }
      if (previous != null && !manager.stopAndAwaitRelease(previous)) error = R.string.acs_local_busy
      else if (manager.requestStart(registered, install, metered) == null) error = R.string.acs_local_busy
      else { discovery.close(); tab = 0; showBuiltins = false; revision++ }
    }
    if (!install && previous == null) {
      launch()
    } else {
      // 只授权页面明确展示过的计费下载和停服代次，网络变化仍由下载器暂停。
      val detail = listOfNotNull(
          if (asset.experimental) context.getString(R.string.acs_local_experimental_detail) else null,
          if (install) {
            if (asset.format == LocalModelFormat.EDGE0) {
              context.getString(R.string.acs_local_install_detail_bundled, bytes(asset.bytes))
            } else {
              context.getString(R.string.acs_local_install_detail, bytes(asset.bytes),
                  bytes(manager.apt.downloadBytes))
            }
          } else null,
          if (metered) context.getString(R.string.acs_local_metered) else null,
          if (previous != null) context.getString(R.string.acs_local_switch, asset.name) else null,
      ).joinToString("\n\n")
      confirmation = Confirmation(asset.name, detail,
          if (previous != null) R.string.acs_local_switch_action else R.string.acs_local_install, launch)
    }
  }

  fun measure(target: LocalModelRunTarget) {
    if (measurement != null) return
    val token = ModelCancellationToken()
    measurement = token
    error = null
    scope.launch {
      try {
        val sample = withContext(Dispatchers.IO) { manager.measure(target, token) }
        if (sample == null && manager.readyTarget(target.model) == target) error = R.string.acs_local_speed_failed
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        error = R.string.acs_local_speed_failed
      } finally {
        measurement = null
        revision++
      }
    }
  }

  BackHandler(enabled = discovery.repo != null && confirmation == null && !connecting) { discovery.close() }
  LaunchedEffect(tab) {
    if (tab == 1 && !discovery.searched) discovery.search(true)
  }
  if (connecting) {
    ExternalConnection(manager, onCancel = { connecting = false }, onSaved = onBack)
    return
  }
  confirmation?.let { pending ->
    val cancel = { confirmation = null }
    BackHandler(onBack = cancel)
    ManagePage(title = pending.title, onBack = cancel, bottomBar = {
      ManageBottomBar(onCancel = cancel, confirmText = stringResource(pending.button), onConfirm = {
        if (confirmation === pending) { confirmation = null; dispatch(pending.run) }
      })
    }) {
      Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Spacing.lg)) {
        Text(pending.detail, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
      }
    }
    return
  }

  ManagePage(title = stringResource(if (discovery.repo == null) R.string.acs_local_model else R.string.acs_hub_versions),
      onBack = { if (discovery.repo != null) discovery.close() else onBack() }, actions = {
    TextButton(enabled = !busy, onClick = { error = null; revision++ }) {
      Text(stringResource(R.string.acs_local_recheck))
    }
  }, bottomBar = {
    error?.let { Text(stringResource(it), Modifier.padding(Spacing.md), color = MaterialTheme.colorScheme.error) }
  }) {
    val cardColor = ideThemeColor(R.attr.colorSurfaceContainer)
    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
      if (discovery.repo == null) {
        val tabs = listOf(R.string.acs_hub_mine, R.string.acs_hub_discover, R.string.acs_hub_external)
        TabRow(selectedTabIndex = tab, containerColor = ideThemeColor(android.R.attr.colorBackground)) {
          tabs.forEachIndexed { index, label ->
            Tab(selected = tab == index, onClick = { tab = index }, text = { Text(stringResource(label)) })
          }
        }
      }
      if (tab == 2) {
        SettingsGroup(color = cardColor) {
          SettingsRow(title = stringResource(R.string.acs_local_connect),
              subtitle = stringResource(R.string.acs_local_connection_hint),
              enabled = !busy && measurement == null, onClick = { error = null; connecting = true })
        }
      }
      if (selected != null && tab == 2) {
        TextButton(enabled = !busy, onClick = {
          dispatch {
            error = withContext(Dispatchers.IO) { AssistantModelPicker.restoreExternal(context) }
            if (error == null) onBack()
          }
        }) { Text(stringResource(R.string.acs_local_restore_external)) }
      }
      val data = catalog
      if (data == null) {
        if (error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        return@Column
      }
      val device = data.device
      SettingsGroup(color = cardColor, visible = discovery.repo == null) {
        Column(Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
          Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(device.soc ?: stringResource(R.string.acs_local_cpu_mode), Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium)
            Text(stringResource(status.stage.label), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary)
          }
          Detail(stringResource(R.string.acs_local_device_metadata,
              device.threads, bytes(device.availableRam), bytes(device.totalRam), bytes(device.availableDisk)))
          LinearProgressIndicator(progress = { (device.availableRam.toDouble() / device.totalRam.coerceAtLeast(1)).toFloat().coerceIn(0f, 1f) },
              modifier = Modifier.fillMaxWidth())
          if ((device.thermal ?: 0) >= 2) Detail(stringResource(R.string.acs_local_thermal_warning))
          data.openCl?.let { enabled ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
              Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.acs_local_opencl), style = MaterialTheme.typography.bodyMedium)
                Detail(stringResource(R.string.acs_local_opencl_detail))
              }
              Switch(checked = enabled, enabled = !busy, onCheckedChange = { value ->
                dispatch {
                  withContext(Dispatchers.IO) { manager.openCl = value }
                  revision++
                }
              })
            }
          }
          val name = data.rows.firstOrNull { it.asset.target == status.runTarget?.model }?.asset?.name
          Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(name.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            if (status.stage.active) {
              val target = status.runTarget
              TextButton(enabled = status.stage != Stage.STOPPING && target != null,
                  onClick = { target?.let { manager.stop(it.generation) } }) { Text(stringResource(R.string.acs_local_stop)) }
            }
          }
          status.detail?.let { Detail(it) }
          if (status.stage.active && status.stage != Stage.READY) {
            if (status.total > 0L) {
              val fraction = status.received.toFloat() / status.total
              LinearProgressIndicator(progress = { fraction },
                  modifier = Modifier.fillMaxWidth())
              Detail("${bytes(status.received)} / ${bytes(status.total)}")
            } else LinearProgressIndicator(Modifier.fillMaxWidth())
          }
        }
      }
      if (tab == 2) return@Column
      if (manager.catalog.damaged) Detail(stringResource(R.string.acs_hub_record_damaged))
      if (tab == 1) {
        LocalModelDiscovery(discovery, device, manager, busy || measurement != null) { start(it, true) }
        return@Column
      }
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.acs_hub_installed_count, data.rows.count { it.installed }), Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall)
        TextButton(onClick = { showBuiltins = !showBuiltins }) {
          Text(stringResource(if (showBuiltins) R.string.acs_hub_mine else R.string.acs_hub_bundled))
        }
      }
      OutlinedButton(onClick = { tab = 1 }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.acs_hub_add)) }
      val preferred = data.rows.firstOrNull {
        !it.asset.experimental && it.assessment.installBlock == null && it.assessment.startBlock == null
      }
      val rows = data.rows.filter { showBuiltins || it.installed || it.asset.community != null ||
          it.assessment.modelBytesLeft < it.asset.bytes || it.asset.target == selected?.model || it.asset.target == status.runTarget?.model }
      if (rows.isEmpty()) Detail(stringResource(R.string.acs_hub_mine_empty))
      for (row in rows) {
        val asset = row.asset
        val ready = status.runTarget?.takeIf { status.stage == Stage.READY && it.model == asset.target }
        val uriHandler = LocalUriHandler.current
        SettingsGroup(color = cardColor) {
          Column(Modifier.padding(Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            val title = if (selected?.model == asset.target) stringResource(R.string.acs_local_current, asset.name)
                else asset.name
            val tag = when {
              asset.experimental -> stringResource(R.string.acs_local_experimental)
              preferred == row && selected?.model != asset.target -> stringResource(R.string.acs_local_recommended)
              else -> null
            }
            Text(listOfNotNull(title, tag).joinToString(" · "), style = MaterialTheme.typography.titleMedium)
            Detail(listOf(asset.parameters, asset.quantization, bytes(asset.bytes), asset.publisher,
                asset.license.ifBlank { context.getString(R.string.acs_hub_unknown_license) }).joinToString(" · "))
            if (asset.baseModel.isNotBlank()) {
              Detail(stringResource(R.string.acs_local_base_model, asset.baseModel))
            }
            if (!row.installed) {
              Detail(stringResource(R.string.acs_local_disk_needed, bytes(row.assessment.modelBytesLeft),
                  bytes(row.assessment.requiredDisk)))
              Detail(stringResource(R.string.acs_local_ram_needed, bytes(row.assessment.requiredRam)))
            }
            // 同机型估算只来自通用 CPU 包实测；变体或 GPU 不显示。
            if (row.installed) Speed(row, device, manager.runtimeEstimateVersion.takeUnless { data.openCl == true })
            if (ready != null) {
              Button(enabled = !busy && measurement == null, onClick = {
                dispatch {
                  if (withContext(Dispatchers.IO) { selection.useForChat(manager, ready) }) {
                    ManageChangeSignal.markChanged()
                    onBack()
                  } else error = R.string.acs_local_run_expired
                }
              }) { Text(stringResource(R.string.acs_local_start_chat)) }
              if (asset.format != LocalModelFormat.EDGE0) {
                TextButton(enabled = !busy && measurement == null, onClick = { measure(ready) }) {
                  Text(stringResource(if (measurement == null) R.string.acs_local_measure_speed
                      else R.string.acs_local_measuring_speed))
                }
              }
            } else {
              if (row.installed) Detail(stringResource(R.string.acs_local_installed))
              val check = row.assessment
              val block = if (row.installed) check.startBlock else check.installBlock
              if (block != null) Detail(stringResource(block.messageRes))
              else if (!row.installed && check.startBlock == LocalModelPreflight.Block.AVAILABLE_RAM) {
                Detail(stringResource(R.string.acs_local_ram_wait))
              }
              val inProgress = status.stage.active && status.runTarget?.model == asset.target
              Button(enabled = !busy && !inProgress && block == null, onClick = { start(asset, !row.installed) }) {
                Text(stringResource(when {
                  row.installed -> R.string.acs_local_start
                  check.modelBytesLeft < asset.bytes -> R.string.acs_local_continue_download
                  else -> R.string.acs_local_install
                }))
              }
              if (row.installed && !status.stage.active) {
                if (check.installBlock == LocalModelPreflight.Block.DISK) Detail(stringResource(R.string.acs_local_disk_block))
                TextButton(enabled = !busy && check.installBlock == null, onClick = { start(asset, true) }) {
                  Text(stringResource(R.string.acs_local_repair))
                }
              }
            }
            FlowRow(Modifier.fillMaxWidth()) {
              TextButton(onClick = {
                runCatching { uriHandler.openUri(asset.licenseUrl) }.onFailure { error = R.string.acs_local_unavailable_license }
              }) { Text(stringResource(R.string.acs_local_license)) }
              val unused = !status.stage.active || status.stage == Stage.READY && ready == null
              if (unused && (row.assessment.modelBytesLeft < asset.bytes || asset.community != null)) {
                TextButton(enabled = !busy, onClick = {
                  confirmation = Confirmation(asset.name, context.getString(R.string.acs_local_remove_confirm, asset.name),
                      R.string.acs_local_remove) {
                    val removed = withContext(Dispatchers.IO) { runCatching { manager.delete(asset) }.getOrDefault(false) }
                    if (!removed) error = R.string.acs_local_file_action_failed
                    revision++
                  }
                }) { Text(stringResource(R.string.acs_local_remove), color = MaterialTheme.colorScheme.error) }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun Detail(value: String) {
  Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Speed(row: ModelRow, device: LocalModelPreflight.Device, version: String?) {
  val speed = row.speed
  val estimate = version?.let { LocalModelPreflight.estimateDecodeSeconds(row.asset.target, device, it) }
  Detail(when {
    speed != null -> stringResource(R.string.acs_local_speed_measured, speed.first, speed.second)
    estimate != null -> stringResource(R.string.acs_local_speed_estimated,
        floor(estimate.start * 1000) / 1000, ceil(estimate.endInclusive * 1000) / 1000)
    else -> stringResource(R.string.acs_local_speed_unknown)
  })
}

@Composable
private fun ExternalConnection(manager: LocalModelManager, onCancel: () -> Unit, onSaved: () -> Unit) {
  val context = LocalContext.current
  val prefs = remember { PreferenceManager.getDefaultSharedPreferences(context) }
  val store = remember { ProviderConfigStore(context) }
  var draft by remember { mutableStateOf<ManageProviderItem?>(null) }
  LaunchedEffect(store) {
    draft = withContext(Dispatchers.IO) {
      ManageProviderItem.localDraft(store.find(PROVIDER_ID), prefs.getString(ManageProviderItem.LOCAL_URL_KEY, null),
          prefs.getString(ManageProviderItem.LOCAL_MODEL_KEY, null))
    }
  }
  BackHandler(onBack = onCancel)
  if (draft == null) {
    ManagePage(title = stringResource(R.string.acs_local_connect), onBack = onCancel) {
      LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    return
  }
  ProviderEditPage(existing = draft, isNew = false, onCancel = onCancel,
      onFetchModels = { item ->
        if (manager.blocksExternal(item.baseUrl)) emptyList<String>() to context.getString(R.string.acs_local_port_reserved)
        else fetchProviderModels(context, item)
      },
      onSave = { item ->
        val failure = withContext(Dispatchers.IO) {
          if (manager.blocksExternal(item.baseUrl)) return@withContext R.string.acs_local_port_reserved
          // 仅在用户保存外接配置时写入；现有记录的协议、头、密钥和其它槽位仍由同一张表单维护。
          val config = item.toConfig()
          if (store.find(PROVIDER_ID) != null || item.needsLocalRecord()) {
            store.upsert(config)
            if (store.find(PROVIDER_ID)?.let { ManageProviderItem.of(it) } != item) {
              return@withContext R.string.acs_local_selection_write_failed
            }
          } else {
            val saved = prefs.edit().putString(ManageProviderItem.LOCAL_URL_KEY, item.baseUrl)
                .putString(ManageProviderItem.LOCAL_MODEL_KEY, item.mainModel).commit()
            if (!saved) return@withContext R.string.acs_local_selection_write_failed
          }
          AssistantModelPicker.selectExternalModel(context, PROVIDER_ID, ContextSizeParser.stripSuffix(item.mainModel))
        }
        if (failure == null) onSaved()
        failure?.let { context.getString(it) }
      })
}
