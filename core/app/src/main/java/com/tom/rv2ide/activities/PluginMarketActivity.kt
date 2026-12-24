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
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.tom.rv2ide.R
import com.tom.rv2ide.app.EdgeToEdgeIDEActivity
import com.tom.rv2ide.plugins.host.PluginHostRuntime
import com.tom.rv2ide.plugins.market.MarketPlugin
import com.tom.rv2ide.plugins.market.PluginMarket
import com.tom.rv2ide.plugins.market.PluginMarketIndex
import com.tom.rv2ide.plugins.market.TrustLevel
import com.tom.rv2ide.plugins.market.isNewerVersion
import com.tom.rv2ide.plugins.repository.PluginRepositoryImpl
import com.tom.rv2ide.preferences.dialogFieldColumn
import com.tom.rv2ide.ui.WorkspacePage
import com.tom.rv2ide.utils.DialogUtils
import com.tom.rv2ide.utils.MirrorSources
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 官方插件市场页面。
 *
 * <p>目录来自 `android-acs-plugins` 的 `index.json`；插件包走 [PluginMarket] 的三源下载与
 * SHA-256 校验。安装前仍复用插件管理页的同一套确认流程（权限、覆盖安装签名校验）。
 */
class PluginMarketActivity : EdgeToEdgeIDEActivity() {
  private lateinit var page: WorkspacePage
  private lateinit var repository: PluginRepositoryImpl
  private var entries: List<MarketPlugin> = emptyList()
  private var installed: Map<String, String> = emptyMap()
  private var loading = false
  private var failure: String? = null
  private var installJob: Job? = null

  override fun bindLayout(): View {
    page = WorkspacePage(this, R.string.plugin_market_title, R.string.plugin_market_search, ::render)
    with(page.ui) {
      page.header.addView(
        icon(R.drawable.ic_add_module, R.string.plugin_submission_title) {
          startActivity(Intent(this@PluginMarketActivity, PluginSubmissionActivity::class.java))
        },
      )
      page.header.addView(icon(R.drawable.ic_refresh, R.string.plugin_reload) { load(force = true) })
    }
    return page.root
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    repository = PluginRepositoryImpl({ PluginHostRuntime.getManager() }, File(filesDir, "plugins"))
    load(force = false)
  }

  override fun onResume() {
    super.onResume()
    if (entries.isEmpty()) return
    // 返回本页时刷新「已安装」状态（例如在插件管理页卸载后回来）。
    lifecycleScope.launch {
      installed = loadInstalled()
      render()
    }
  }

  private fun load(force: Boolean) {
    lifecycleScope.launch {
      loading = true
      failure = null
      render()
      installed = loadInstalled()
      val result = PluginMarket.loadIndex(this@PluginMarketActivity, force = force)
      result.fold(
        onSuccess = { index: PluginMarketIndex -> entries = index.plugins },
        onFailure = { error -> failure = error.message ?: getString(R.string.plugin_operation_failed, "") },
      )
      loading = false
      render()
    }
  }

  private suspend fun loadInstalled(): Map<String, String> = repository.getAllPlugins().getOrDefault(emptyList()).associate { it.metadata.id to it.metadata.version }

  private fun render() =
    with(page.ui) {
      page.list.removeAllViews()
      page.count.text = getString(R.string.plugin_market_count, entries.size, installed.size)
      if (loading) {
        page.message(getString(R.string.plugin_market_loading))
        return
      }
      val query = page.query
      val language = resources.configuration.locales[0].language
      val shown =
        entries.filter { plugin ->
          query.isEmpty() ||
            plugin.name.contains(query, true) ||
            plugin.nameZh.contains(query, true) ||
            plugin.id.contains(query, true) ||
            plugin.publisher.contains(query, true) ||
            plugin.description.contains(query, true) ||
            plugin.descriptionZh.contains(query, true) ||
            plugin.category.contains(query, true)
        }
      if (shown.isEmpty()) {
        page.message(failure ?: getString(R.string.plugin_market_empty))
        return
      }
      val versionCode = appVersionCode()
      shown.forEach { plugin ->
        val displayName = plugin.localizedName(language)
        val displayDescription = plugin.localizedDescription(language)
        val availability = availability(plugin, versionCode)
        val end =
          label(
            getString(
              when (availability) {
                Availability.INSTALL -> R.string.plugin_market_install
                Availability.UPDATE -> R.string.plugin_market_update
                Availability.INSTALLED -> R.string.plugin_market_installed
                Availability.DISPUTED -> R.string.plugin_market_disputed
                Availability.INCOMPATIBLE -> R.string.plugin_market_incompatible
                Availability.NEEDS_NEWER_APP -> R.string.plugin_market_requires_newer_app
              },
            ),
            14,
            when (availability) {
              Availability.INSTALL,
              Availability.UPDATE,
              -> style.hot

              Availability.DISPUTED -> style.hot

              else -> style.muted
            },
            true,
          )
        val trust = trustLabel(plugin.trust)
        val subtitle =
          listOf(displayDescription, "${plugin.publisher} · ${plugin.version} · $trust")
            .filter { it.isNotBlank() }
            .joinToString("\n")
        page.item(
          row(
            "$displayName  ${plugin.version}",
            subtitle,
            R.drawable.ic_extensions,
            style.violet,
            style.lilac,
            end = end,
          ) {
            sheet(
              displayName,
              "${plugin.version} · ${plugin.publisher}",
              R.drawable.ic_extensions,
              if (availability == Availability.INSTALL || availability == Availability.UPDATE) {
                if (availability == Availability.UPDATE) {
                  R.string.plugin_market_update
                } else {
                  R.string.plugin_market_install
                }
              } else {
                null
              },
              {
                if (availability == Availability.INSTALL || availability == Availability.UPDATE) {
                  install(plugin)
                }
              },
            ) {
              addView(detail(displayDescription.ifBlank { plugin.id }))
              addView(detail(getString(R.string.plugin_market_by, plugin.publisher.ifBlank { "—" })))
              addView(detail(getString(R.string.plugin_market_size, plugin.sizeLabel.ifBlank { "—" })))
              addView(detail(getString(R.string.plugin_market_trust) + "　" + trust))
              addView(
                detail(
                  getString(R.string.plugin_market_permissions) + "\n" +
                    plugin.permissions.joinToString(", ").ifBlank { getString(R.string.ws_no_permissions) },
                ),
              )
              if (availability != Availability.INSTALL && availability != Availability.UPDATE) {
                addView(
                  detail(
                    when (availability) {
                      Availability.INSTALLED -> {
                        getString(R.string.plugin_market_installed_version, installed[plugin.id].orEmpty())
                      }

                      Availability.DISPUTED -> {
                        getString(R.string.plugin_market_disputed)
                      }

                      Availability.INCOMPATIBLE -> {
                        getString(R.string.plugin_market_incompatible)
                      }

                      Availability.NEEDS_NEWER_APP -> {
                        getString(R.string.plugin_market_requires_newer_app)
                      }

                      else -> {
                        ""
                      }
                    },
                    true,
                  ),
                )
              }
            }
          },
        )
      }
    }

  private fun install(plugin: MarketPlugin) {
    if (installJob?.isActive == true) return
    installJob =
      lifecycleScope.launch {
        var downloaded: File? = null
        var progress: DownloadProgress? = null
        val cancelled = AtomicBoolean(false)
        try {
          val language = resources.configuration.locales[0].language
          val displayName = plugin.localizedName(language)
          val replacing = installed.containsKey(plugin.id)
          // 确认框用市场清单数据立即弹出，不等 5–10 秒的下载；下载完再用包内元数据校验 id。
          val confirmed =
            with(page.ui) {
              confirm(
                if (replacing) {
                  getString(R.string.ws_replace, displayName)
                } else {
                  getString(R.string.plugin_install)
                },
                "$displayName · ${plugin.publisher.ifBlank { "—" }} · ${plugin.version}",
                R.drawable.ic_extensions,
                R.string.ws_install,
              ) {
                addView(
                  detail(
                    getString(
                      R.string.ws_plugin_info,
                      plugin.fileName,
                      "plugin market",
                      plugin.id,
                    ),
                  ),
                )
                addView(
                  detail(
                    getString(R.string.ws_permissions) + "\n" +
                      plugin.permissions.joinToString(", ").ifBlank {
                        getString(R.string.ws_no_permissions)
                      },
                  ),
                )
                addView(detail(getString(R.string.ws_plugin_trust), true))
              }
            }
          if (!confirmed) return@launch
          val dialog =
            DownloadProgress(this@PluginMarketActivity, displayName) {
              cancelled.set(true)
              installJob?.cancel()
            }
          progress = dialog
          dialog.show()
          val file =
            PluginMarket
              .downloadPlugin(this@PluginMarketActivity, plugin) { done, total ->
                if (!cancelled.get()) {
                  runOnUiThread {
                    if (!cancelled.get()) dialog.update(done, total)
                  }
                }
              }.getOrThrow()
          downloaded = file
          dialog.verifying()
          val meta = repository.getPluginMetadataFromFile(file).getOrThrow()
          check(meta.id == plugin.id) { getString(R.string.plugin_market_mismatch) }
          val replacingNow =
            repository.getAllPlugins().getOrThrow().any { it.metadata.id == meta.id }
          if (replacingNow) {
            check(repository.haveMatchingSignatures(file, meta.id).getOrThrow()) {
              getString(R.string.ws_signature)
            }
          }
          repository.installPluginFromFile(file).getOrThrow()
          toast(getString(R.string.plugin_installed))
          installed = loadInstalled()
          render()
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          toast(getString(R.string.plugin_install_failed, e.message.orEmpty()))
        } finally {
          cancelled.set(true)
          progress?.dismiss()
          downloaded?.delete()
        }
      }
  }

  /** 下载插件包时的可取消进度对话框（确定进度 + 已下载/总大小）。 */
  private class DownloadProgress(
    private val context: PluginMarketActivity,
    pluginName: String,
    private val onCancel: () -> Unit,
  ) {
    private val bar =
      LinearProgressIndicator(context).apply {
        isIndeterminate = true
        max = 100
      }
    private val status =
      TextView(context).apply {
        text = context.getString(R.string.plugin_market_downloading)
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
      }
    private val dialog =
      DialogUtils
        .newMaterialDialogBuilder(context)
        .setTitle(pluginName)
        .setView(dialogFieldColumn(context, bar, status))
        .setNegativeButton(android.R.string.cancel) { _, _ ->
          dismiss()
          onCancel()
        }.setCancelable(false)
        .create()

    fun show() {
      dialog.show()
    }

    fun dismiss() {
      if (dialog.isShowing) dialog.dismiss()
    }

    fun update(
      downloaded: Long,
      total: Long,
    ) {
      if (total > 0) {
        bar.isIndeterminate = false
        val percent = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
        bar.progress = percent
        status.text =
          context.getString(
            R.string.plugin_market_download_progress,
            percent,
            MirrorSources.sizeText(downloaded),
            MirrorSources.sizeText(total),
          )
      } else {
        status.text =
          context.getString(
            R.string.plugin_market_download_progress_unknown,
            MirrorSources.sizeText(downloaded),
          )
      }
    }

    fun verifying() {
      bar.isIndeterminate = true
      status.text = context.getString(R.string.plugin_market_verifying)
    }
  }

  private fun availability(
    plugin: MarketPlugin,
    versionCode: Long,
  ): Availability =
    when {
      plugin.trust == TrustLevel.DISPUTED -> Availability.DISPUTED
      !plugin.supports(Build.SUPPORTED_ABIS.toList()) -> Availability.INCOMPATIBLE
      plugin.minAppVersionCode > versionCode -> Availability.NEEDS_NEWER_APP
      installed[plugin.id]?.let { isNewerVersion(plugin.version, it) } == true -> Availability.UPDATE
      installed.containsKey(plugin.id) -> Availability.INSTALLED
      else -> Availability.INSTALL
    }

  private fun trustLabel(trust: TrustLevel): String =
    getString(
      when (trust) {
        TrustLevel.VERIFIED -> R.string.plugin_market_verified
        TrustLevel.COMMUNITY -> R.string.plugin_market_community
        TrustLevel.DISPUTED -> R.string.plugin_market_disputed
      },
    )

  private fun appVersionCode(): Long =
    runCatching {
      val info = packageManager.getPackageInfo(packageName, 0)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        info.longVersionCode
      } else {
        info.versionCode.toLong()
      }
    }.getOrDefault(0L)

  private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

  private enum class Availability {
    INSTALL,
    UPDATE,
    INSTALLED,
    DISPUTED,
    INCOMPATIBLE,
    NEEDS_NEWER_APP,
  }
}
