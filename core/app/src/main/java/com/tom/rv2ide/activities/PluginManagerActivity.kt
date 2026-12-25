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
package com.tom.rv2ide.activities

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.google.android.material.materialswitch.MaterialSwitch
import com.tom.rv2ide.R
import com.tom.rv2ide.app.EdgeToEdgeIDEActivity
import com.tom.rv2ide.plugins.host.PluginHostRuntime
import com.tom.rv2ide.plugins.repository.PluginRepositoryImpl
import com.tom.rv2ide.ui.WorkspacePage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.appdevforall.codeonthego.plugins.PluginInfo
import java.io.File

class PluginManagerActivity : EdgeToEdgeIDEActivity() {
  private lateinit var repository: PluginRepositoryImpl
  private lateinit var page: WorkspacePage
  private lateinit var errors: TextView
  private var plugins = emptyList<PluginInfo>()
  private var filter = 0
  private var loadFailure: String? = null
  private val picker =
    registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      if (uri != null) install(uri)
    }

  override fun bindLayout(): View {
    page = WorkspacePage(this, R.string.plugin_manager_title, R.string.ws_plugin_search, ::render)
    with(page.ui) {
      page.header.addView(
        icon(R.drawable.ic_download, R.string.plugin_market_title) {
          startActivity(Intent(this@PluginManagerActivity, PluginMarketActivity::class.java))
        },
      )
      page.header.addView(icon(R.drawable.ic_refresh, R.string.plugin_reload) { reloadPlugins() })
      val names =
        listOf(
          getString(R.string.ws_all),
          getString(R.string.plugin_state_enabled),
          getString(R.string.plugin_state_disabled),
          getString(R.string.ws_plugin_errors, 0),
        )
      val filters =
        filters(names) {
          filter = it
          render()
        }
      filters.setPadding(dp(17), 0, dp(17), 0)
      errors = (filters.getChildAt(0) as android.view.ViewGroup).getChildAt(3) as TextView
      page.panel.addView(filters, 2)
      page.footer(R.string.ws_plugin_file, R.drawable.ic_add_module) { picker.launch(arrayOf("*/*")) }
    }
    return page.root
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    repository = PluginRepositoryImpl({ PluginHostRuntime.getManager() }, File(filesDir, "plugins"))
    if (savedInstanceState == null) handlePendingInstallExtra(intent)
  }

  override fun onResume() {
    super.onResume()
    // 从插件市场安装/更新后返回时，管理页需要重新读取插件列表。
    refresh()
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handlePendingInstallExtra(intent)
  }

  private fun handlePendingInstallExtra(intent: Intent) {
    val path = intent.getStringExtra(EXTRA_PENDING_INSTALL_FILE_PATH) ?: return
    intent.removeExtra(EXTRA_PENDING_INSTALL_FILE_PATH)
    install(Uri.fromFile(File(path)))
  }

  private fun refresh() {
    lifecycleScope.launch {
      val result = repository.getAllPlugins()
      loadFailure = result.exceptionOrNull()?.let { getString(R.string.plugin_operation_failed, it.message.orEmpty()) }
      plugins = result.getOrDefault(emptyList())
      render()
    }
  }

  private fun render() =
    with(page.ui) {
      page.list.removeAllViews()
      errors.text = getString(R.string.ws_plugin_errors, plugins.count { it.loadError != null })
      page.count.text =
        getString(
          R.string.ws_plugin_count,
          plugins.size,
          plugins.count { it.isEnabled && it.loadError == null },
        )
      val query = page.query
      val shown =
        plugins.filter { info ->
          val group =
            when {
              info.loadError != null -> 3
              info.isEnabled -> 1
              else -> 2
            }
          (filter == 0 || group == filter) &&
            with(info.metadata) {
              name.contains(query, true) || author.contains(query, true) || id.contains(query, true)
            }
        }
      if (shown.isEmpty()) {
        page.message(
          loadFailure ?: getString(if (plugins.isEmpty()) R.string.plugin_no_plugins else R.string.ws_none),
        )
      }
      shown.forEach { info ->
        val plugin = info.metadata
        val toggle =
          MaterialSwitch(this@PluginManagerActivity).apply {
            contentDescription = plugin.name
            isChecked = info.isEnabled
            setOnClickListener {
              isEnabled = false
              togglePlugin(info)
            }
          }
        val state =
          when {
            info.loadError != null -> getString(R.string.plugin_state_load_error, info.loadError)
            info.isEnabled -> getString(R.string.plugin_state_enabled)
            else -> getString(R.string.plugin_state_disabled)
          }
        val description = listOf(plugin.description, "$state · ${plugin.author}").filter { it.isNotBlank() }
        page.item(
          row(
            "${plugin.name}  ${plugin.version}",
            description.joinToString("\n"),
            R.drawable.ic_extensions,
            if (info.isEnabled) style.ok else style.violet,
            if (info.isEnabled) style.mint else style.lilac,
            end = toggle,
          ) {
            sheet(plugin.name, plugin.id, R.drawable.ic_extensions) { dialog ->
              addView(detail(state, info.loadError != null))
              pluginProvenance(plugin)?.let { addView(detail(it)) }
              addView(
                action(R.string.plugin_uninstall) {
                  dialog.dismiss()
                  sheet(
                    getString(R.string.ws_remove, plugin.name),
                    plugin.id,
                    R.drawable.ic_extensions,
                    R.string.plugin_uninstall,
                    { uninstallPlugin(info) },
                  ) {}
                },
              )
            }
          },
        )
      }
    }

  /**
   * 01 P2：插件来源（Provenance）详情。旧 `.cgp` 没有 vcsRevision/buildTimestamp 字段，
   * 按契约省略对应行；两者都没有时返回 null，不显示空块。
   */
  private fun pluginProvenance(plugin: org.appdevforall.codeonthego.plugins.PluginMetadata): String? {
    val lines = mutableListOf<String>()
    plugin.vcsRevision?.takeIf { it.isNotBlank() }?.let {
      lines += getString(R.string.ws_plugin_provenance_revision, it)
    }
    plugin.buildTimestamp?.takeIf { it.isNotBlank() }?.let {
      lines += getString(R.string.ws_plugin_provenance_build_time, it)
    }
    return lines.takeIf { it.isNotEmpty() }?.joinToString("\n")
  }

  private fun togglePlugin(info: PluginInfo) {
    lifecycleScope.launch {
      val result =
        if (info.isEnabled) {
          repository.disablePlugin(info.metadata.id)
        } else {
          repository.enablePlugin(info.metadata.id)
        }
      result.onFailure { toast(getString(R.string.plugin_operation_failed, it.message.orEmpty())) }
      refresh()
    }
  }

  private fun uninstallPlugin(info: PluginInfo) {
    lifecycleScope.launch {
      repository
        .uninstallPlugin(info.metadata.id)
        .onSuccess { toast(getString(R.string.plugin_uninstalled)) }
        .onFailure { toast(getString(R.string.plugin_operation_failed, it.message.orEmpty())) }
      refresh()
    }
  }

  private fun reloadPlugins() {
    lifecycleScope.launch {
      repository.reloadPlugins().onFailure { toast(getString(R.string.plugin_operation_failed, it.message.orEmpty())) }
      refresh()
    }
  }

  private fun install(uri: Uri) {
    lifecycleScope.launch {
      // 仓库安装后会删除输入文件。即使来自内部 Intent，也只传本次生成的副本。
      var temp: File? = null
      try {
        val name =
          withContext(Dispatchers.IO) {
            if (uri.scheme == "file") {
              uri.lastPathSegment.orEmpty()
            } else {
              contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
              } ?: "plugin.cgp"
            }
          }
        val file =
          withContext(Dispatchers.IO) {
            File.createTempFile("install-", if (name.endsWith(".apk", true)) ".apk" else ".cgp", cacheDir).also {
              temp = it
              checkNotNull(contentResolver.openInputStream(uri)).use { input ->
                it.outputStream().use { output -> input.copyTo(output) }
              }
            }
          }
        val meta = repository.getPluginMetadataFromFile(file).getOrThrow()
        val replacing = repository.getAllPlugins().getOrThrow().any { it.metadata.id == meta.id }
        if (replacing) {
          check(repository.haveMatchingSignatures(file, meta.id).getOrThrow()) {
            getString(R.string.ws_signature)
          }
        }
        val title = if (replacing) getString(R.string.ws_replace, meta.name) else getString(R.string.plugin_install)
        val confirmed =
          with(page.ui) {
            confirm(title, "${meta.name} · ${meta.author} · ${meta.version}", R.drawable.ic_extensions, R.string.ws_install) {
              addView(detail(getString(R.string.ws_plugin_info, name, uri.authority ?: uri.scheme, meta.id)))
              addView(
                detail(
                  getString(R.string.ws_permissions) + "\n" +
                    meta.permissions.joinToString(", ").ifBlank { getString(R.string.ws_no_permissions) },
                ),
              )
              addView(detail(getString(R.string.ws_plugin_trust), true))
            }
          }
        if (!confirmed) return@launch
        repository.installPluginFromFile(file).getOrThrow()
        toast(getString(R.string.plugin_installed))
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        toast(getString(R.string.plugin_install_failed, e.message.orEmpty()))
      } finally {
        temp?.delete()
      }
      refresh()
    }
  }

  private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

  companion object {
    const val EXTRA_PENDING_INSTALL_FILE_PATH = "pending_install_file_path"
  }
}
