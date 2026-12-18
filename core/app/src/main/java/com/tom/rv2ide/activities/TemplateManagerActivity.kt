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

import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.google.android.material.tabs.TabLayout
import com.tom.rv2ide.R
import com.tom.rv2ide.app.EdgeToEdgeIDEActivity
import com.tom.rv2ide.templates.AtcInterface
import com.tom.rv2ide.templates.cgt.catalog.TemplateCatalogClient
import com.tom.rv2ide.templates.cgt.catalog.TemplateInstaller
import com.tom.rv2ide.templates.cgt.catalog.TemplatePackageVerifier
import com.tom.rv2ide.ui.WorkspacePage
import com.tom.rv2ide.utils.Environment
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TemplateManagerActivity : EdgeToEdgeIDEActivity() {
  private data class Item(val name: String, val filename: String, val size: Long, val open: () -> Unit)
  private val installed get() = Environment.TEMPLATES_DIR ?: File(filesDir, "templates")
  private val downloads get() = File(Environment.TEMPLATES_CACHE_DIR ?: cacheDir, "downloads")
  private val catalog by lazy { TemplateCatalogClient() }
  private lateinit var page: WorkspacePage
  private lateinit var tabs: TabLayout
  private var items = emptyList<Item>()
  private var message: String? = null
  private var load: Job? = null
  private var downloading = false
  private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null) importFromUri(uri)
  }

  override fun bindLayout(): View {
    page = WorkspacePage(this, R.string.template_manager_title, R.string.ws_template_search, ::render)
    with(page.ui) {
      page.header.addView(icon(R.drawable.ic_refresh, R.string.ws_refresh) { refresh(true) })
      tabs = TabLayout(this@TemplateManagerActivity).apply {
        setBackgroundColor(style.page)
        setTabTextColors(style.muted, style.hot)
        setSelectedTabIndicatorColor(style.fill)
        setTabIndicatorFullWidth(false)
        listOf(R.string.ws_installed, R.string.ws_catalog, R.string.ws_downloads).forEach { addTab(newTab().setText(it)) }
        addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
          override fun onTabSelected(tab: TabLayout.Tab) = refresh()
          override fun onTabUnselected(tab: TabLayout.Tab) = Unit
          override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
      }
      page.panel.addView(tabs, 1)
      page.summary.addView(action(R.string.ws_create) { AtcInterface().create(this@TemplateManagerActivity) })
      page.footer(R.string.ws_template_import, R.drawable.ic_add_module) { picker.launch(arrayOf("*/*")) }
    }
    return page.root
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    refresh()
  }

  private fun refresh(force: Boolean = false) {
    load?.cancel()
    val tab = tabs.selectedTabPosition
    items = emptyList()
    message = getString(R.string.ws_loading)
    render()
    load = lifecycleScope.launch {
      if (tab == 1) {
        val result = withContext(Dispatchers.IO) { catalog.fetchCatalog(force) }
        val source = result.getOrNull()
        message = if (source == null) getString(R.string.ws_catalog_error) else null
        items = source?.templates.orEmpty().map { entry ->
          Item("${entry.name}  ${entry.version}", entry.fileName, entry.size) {
            page.ui.sheet(entry.name, entry.fileName, R.drawable.ic_download, R.string.ws_download, {
              if (!downloading) lifecycleScope.launch {
                downloading = true
                try {
                  val name = requireNotNull(TemplatePackageVerifier.sanitizeBaseName(entry.fileName))
                  withContext(Dispatchers.IO) { catalog.downloadTemplate(entry, File(downloads, "$name.cgt")) }.getOrThrow()
                  tabs.getTabAt(2)?.select()
                } catch (e: CancellationException) {
                  throw e
                } catch (e: Exception) {
                  failed(e)
                } finally {
                  downloading = false
                }
              }
            }) {
              addView(page.ui.detail(entry.description))
              if (source?.fromCache == true) addView(page.ui.detail(getString(R.string.ws_cache)))
            }
          }
        }
      } else {
        items = withContext(Dispatchers.IO) {
          val directory = if (tab == 0) installed else downloads
          directory.listFiles().orEmpty().filter {
            it.isFile && !it.name.startsWith('.') && it.extension.equals("cgt", true) &&
                !it.nameWithoutExtension.equals(TemplateInstaller.RESERVED_BASE_NAME, true)
          }.sortedBy { it.name }.map { file ->
            val report = TemplatePackageVerifier.validateArchive(file).getOrNull()
            val title = report?.templates?.joinToString(" / ") { it.name } ?: file.nameWithoutExtension
            Item(title, file.name, file.length()) {
              if (tab == 0) uninstall(file) else lifecycleScope.launch { install(file, file.name) }
            }
          }
        }
        message = null
      }
      render()
    }
  }

  private fun render() {
    val tab = tabs.selectedTabPosition
    val query = page.query
    val shown = items.filter { it.name.contains(query, true) || it.filename.contains(query, true) }
    page.count.text = getString(R.string.ws_template_count, tabs.getTabAt(tab)?.text, shown.size)
    page.list.removeAllViews()
    if (shown.isEmpty()) page.message(message ?: getString(
        if (tab == 0 && items.isEmpty()) R.string.template_no_templates else R.string.ws_none))
    shown.forEach { item ->
      val subtitle = "${item.filename}\n${Formatter.formatShortFileSize(this, item.size)}"
      with(page.ui) {
        page.item(row(item.name, subtitle, if (tab == 1) R.drawable.ic_download else R.drawable.ic_add_module,
            style.violet, style.lilac, end = if (tab == 0) moreActions(item.open) else null, click = item.open))
      }
    }
    if (tab == 0 && shown.isNotEmpty()) page.list.addView(page.ui.label(getString(R.string.ws_template_note)))
  }

  private fun uninstall(file: File) {
    page.ui.sheet(getString(R.string.ws_remove, file.name), getString(R.string.template_manager_title),
        R.drawable.ic_add_module, R.string.plugin_uninstall, {
          lifecycleScope.launch {
            withContext(Dispatchers.IO) { TemplateInstaller.uninstall(file) }
                .onSuccess { toast(getString(R.string.template_uninstalled)) }.onFailure(::failed)
            refresh()
          }
        }) { addView(page.ui.detail(getString(R.string.ws_template_note))) }
  }

  private fun importFromUri(uri: Uri) {
    lifecycleScope.launch {
      var temp: File? = null
      try {
        val (file, name) = withContext(Dispatchers.IO) {
          val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
          } ?: "template.cgt"
          val file = File.createTempFile("import-", ".cgt", cacheDir)
          temp = file
          checkNotNull(contentResolver.openInputStream(uri)).use { input ->
            file.outputStream().use { input.copyTo(it) }
          }
          file to name
        }
        install(file, name)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        failed(e)
      } finally {
        temp?.delete()
      }
    }
  }

  private suspend fun install(file: File, name: String) {
    val base = TemplatePackageVerifier.sanitizeBaseName(name) ?: return failed(IllegalArgumentException(name))
    val target = File(installed, "$base.cgt")
    val replace = target.exists()
    val title = if (replace) getString(R.string.ws_replace, target.name) else getString(R.string.template_import)
    if (!page.ui.confirm(title, target.name, R.drawable.ic_add_module, R.string.ws_install) {
          addView(page.ui.detail(Formatter.formatShortFileSize(context, file.length())))
        }) return
    withContext(Dispatchers.IO) { TemplateInstaller.install(file, target.name, installed, replace) }
        .onSuccess {
          toast(getString(R.string.template_installed))
          if (tabs.selectedTabPosition == 0) refresh() else tabs.getTabAt(0)?.select()
        }.onFailure(::failed)
  }

  private fun failed(error: Throwable) = toast(getString(R.string.plugin_operation_failed, error.message.orEmpty()))
  private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
