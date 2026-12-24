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
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.google.android.material.tabs.TabLayout
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.tom.rv2ide.R
import com.tom.rv2ide.app.EdgeToEdgeIDEActivity
import com.tom.rv2ide.templates.AtcInterface
import com.tom.rv2ide.templates.android.TemplateRegistry
import com.tom.rv2ide.templates.cgt.catalog.TemplateCatalogClient
import com.tom.rv2ide.templates.cgt.catalog.TemplateCatalogEntry
import com.tom.rv2ide.templates.cgt.catalog.TemplateDescriptor
import com.tom.rv2ide.templates.cgt.catalog.TemplateInstaller
import com.tom.rv2ide.templates.cgt.catalog.TemplatePackageVerifier
import com.tom.rv2ide.templates.manager.CgtFileItem
import com.tom.rv2ide.templates.manager.DownloadFilesRepository
import com.tom.rv2ide.templates.manager.DownloadFilesRepositoryImpl
import com.tom.rv2ide.templates.manager.PreparedTemplateInstall
import com.tom.rv2ide.templates.manager.TemplateCollectionNaming
import com.tom.rv2ide.templates.manager.TemplateCollectionRepository
import com.tom.rv2ide.templates.manager.TemplateCollectionRepositoryImpl
import com.tom.rv2ide.templates.manager.TemplateProvenance
import com.tom.rv2ide.templates.manager.TemplateRepository
import com.tom.rv2ide.templates.manager.TemplateRepositoryImpl
import com.tom.rv2ide.templates.manager.detailText
import com.tom.rv2ide.templates.manager.effectiveDisplayName
import com.tom.rv2ide.templates.manager.matchesCatalogEntry
import com.tom.rv2ide.templates.manager.prepareInstall
import com.tom.rv2ide.templates.manager.versionLabel
import com.tom.rv2ide.ui.WorkspacePage
import com.tom.rv2ide.utils.Environment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * 06 阶段 2：模板管理页（已安装 / 远程目录 / 下载文件），沿用 WorkspacePage 视图风格。
 * 所有安装入口（SAF 选择、下载列表、远程目录）统一走
 * [com.tom.rv2ide.templates.manager.prepareInstall] → 确认/冲突重命名或覆盖 →
 * [TemplateCollectionRepository.installCollection]；卸载/删除走 [TemplateRepository]。
 */
class TemplateManagerActivity : EdgeToEdgeIDEActivity() {
  private sealed class Row {
    abstract val title: String

    abstract fun matches(query: String): Boolean

    data class FileRow(
      val item: CgtFileItem,
      val details: List<TemplateDescriptor>,
      val version: String?,
    ) : Row() {
      override val title: String = item.effectiveDisplayName

      override fun matches(query: String): Boolean =
        title.contains(query, ignoreCase = true) ||
          item.name.contains(query, ignoreCase = true) ||
          details.any {
            it.name.contains(query, ignoreCase = true) ||
              it.description.orEmpty().contains(query, ignoreCase = true)
          } ||
          item.templates.any { it.templateNameStr.contains(query, ignoreCase = true) }
    }

    data class CatalogRow(
      val entry: TemplateCatalogEntry,
      val installed: CgtFileItem?,
      val updateAvailable: Boolean,
      val fromCache: Boolean,
    ) : Row() {
      override val title: String = entry.name

      override fun matches(query: String): Boolean =
        title.contains(query, ignoreCase = true) ||
          entry.fileName.contains(query, ignoreCase = true) ||
          entry.description.contains(query, ignoreCase = true) ||
          entry.version.contains(query, ignoreCase = true)
    }
  }

  private lateinit var page: WorkspacePage
  private lateinit var tabs: TabLayout
  private var rows = emptyList<Row>()
  private var message: String? = null
  private var load: Job? = null
  private var downloading = false
  private var installing = false

  private val templatesDir: File by lazy {
    Environment.TEMPLATES_DIR ?: File(filesDir, "templates").also { it.mkdirs() }
  }
  private val downloadsDir: File by lazy {
    File(Environment.TEMPLATES_CACHE_DIR ?: cacheDir, "downloads").also { it.mkdirs() }
  }
  private val stagingDir: File by lazy {
    (Environment.TEMPLATES_STAGING_DIR ?: File(cacheDir, "template-staging")).also {
      it.mkdirs()
    }
  }
  private val templateRepository: TemplateRepository by lazy {
    TemplateRepositoryImpl(templatesDir, downloadsDir) { TemplateRegistry.reloadExternal() }
  }
  private val collectionRepository: TemplateCollectionRepository by lazy {
    TemplateCollectionRepositoryImpl(templatesDir) { TemplateRegistry.reloadExternal() }
  }
  private val downloadsRepository: DownloadFilesRepository by lazy {
    DownloadFilesRepositoryImpl(downloadsDir)
  }
  private val catalog by lazy { TemplateCatalogClient() }

  private val picker =
    registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      if (uri != null) importFromUri(uri)
    }

  override fun bindLayout(): View {
    page = WorkspacePage(this, R.string.template_manager_title, R.string.ws_template_search, ::render)
    with(page.ui) {
      page.header.addView(icon(R.drawable.ic_refresh, R.string.ws_refresh) { refresh(true) })
      tabs =
        TabLayout(this@TemplateManagerActivity).apply {
          setBackgroundColor(style.page)
          setTabTextColors(style.muted, style.hot)
          setSelectedTabIndicatorColor(style.fill)
          setTabIndicatorFullWidth(false)
          listOf(R.string.ws_installed, R.string.ws_catalog, R.string.ws_downloads).forEach {
            addTab(newTab().setText(it))
          }
          addOnTabSelectedListener(
            object : TabLayout.OnTabSelectedListener {
              override fun onTabSelected(tab: TabLayout.Tab) = refresh()

              override fun onTabUnselected(tab: TabLayout.Tab) = Unit

              override fun onTabReselected(tab: TabLayout.Tab) = Unit
            },
          )
        }
      page.panel.addView(tabs, 1)
      page.summary.addView(
        action(R.string.ws_create) { AtcInterface().create(this@TemplateManagerActivity) },
      )
      page.footer(R.string.ws_template_import, R.drawable.ic_add_module) {
        picker.launch(arrayOf("*/*"))
      }
    }
    return page.root
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    lifecycleScope.launch {
      collectionRepository.installs.collect { refresh() }
    }
  }

  override fun onResume() {
    super.onResume()
    refresh()
  }

  private fun refresh(force: Boolean = false) {
    if (!::tabs.isInitialized) return
    load?.cancel()
    val tab = tabs.selectedTabPosition
    rows = emptyList()
    message = getString(R.string.ws_loading)
    render()
    load =
      lifecycleScope.launch {
        try {
          when (tab) {
            1 -> loadCatalog(force)
            else -> loadFiles(installedTab = tab == 0)
          }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          message = getString(R.string.ws_template_load_failed, e.message.orEmpty())
          rows = emptyList()
        }
        render()
      }
  }

  private suspend fun loadFiles(installedTab: Boolean) {
    val result = templateRepository.listTemplateFiles()
    val all = result.getOrNull()
    if (all == null) {
      message =
        getString(R.string.ws_template_load_failed, failureReason(result.exceptionOrNull()))
      rows = emptyList()
      return
    }
    val selected =
      if (installedTab) {
        all.filter { it.installed }.sortedBy { it.name.lowercase() }
      } else {
        val parsedByPath = all.filter { !it.installed }.associateBy { it.file.absolutePath }
        downloadsRepository.list("cgt").mapNotNull { parsedByPath[it.file.absolutePath] }
      }
    rows =
      withContext(Dispatchers.IO) {
        selected.map { item ->
          val descriptors =
            runCatching {
              TemplatePackageVerifier.validateArchive(item.file).getOrThrow().templates
            }.getOrDefault(emptyList())
          Row.FileRow(
            item = item,
            details = descriptors,
            version = descriptors.firstOrNull()?.version,
          )
        }
      }
    message = null
  }

  private suspend fun loadCatalog(force: Boolean) {
    val catalogResult = withContext(Dispatchers.IO) { catalog.fetchCatalog(force) }
    val source = catalogResult.getOrNull()
    if (source == null) {
      message = getString(R.string.ws_catalog_error)
      rows = emptyList()
      return
    }
    val installed =
      templateRepository
        .listTemplateFiles()
        .getOrNull()
        .orEmpty()
        .filter { it.installed }
    rows =
      withContext(Dispatchers.IO) {
        source.templates.map { entry ->
          val matched = installed.firstOrNull { it.matchesCatalogEntry(entry) }
          val update =
            matched != null && TemplateInstaller.isUpdateAvailable(matched.file, entry)
          Row.CatalogRow(
            entry = entry,
            installed = matched,
            updateAvailable = update,
            fromCache = source.fromCache,
          )
        }
      }
    message = null
  }

  private fun render() {
    if (!::tabs.isInitialized) return
    val tab = tabs.selectedTabPosition
    val query = page.query
    val shown = rows.filter { it.matches(query) }
    page.count.text = getString(R.string.ws_template_count, tabs.getTabAt(tab)?.text, shown.size)
    page.list.removeAllViews()
    if (shown.isEmpty()) {
      val emptyMessage =
        message
          ?: getString(
            when {
              tab == 0 && rows.isEmpty() -> R.string.template_no_templates
              tab == 2 && rows.isEmpty() -> R.string.ws_no_downloads
              else -> R.string.ws_none
            },
          )
      page.message(emptyMessage)
    }
    shown.forEach { row ->
      when (row) {
        is Row.FileRow -> renderFileRow(row)
        is Row.CatalogRow -> renderCatalogRow(row)
      }
    }
    if (tab == 0 && shown.isNotEmpty()) {
      page.list.addView(page.ui.label(getString(R.string.ws_template_note)))
    }
  }

  private fun renderFileRow(fileRow: Row.FileRow) {
    val item = fileRow.item
    val meta = mutableListOf<String>()
    meta +=
      getString(
        if (item.provenance == TemplateProvenance.PLUGIN) {
          R.string.ws_template_provenance_plugin
        } else {
          R.string.ws_template_provenance_user
        },
      )
    if (item.templates.size > 1) {
      meta += getString(R.string.ws_template_count_items, item.templates.size)
    }
    versionLabel(fileRow.version).takeIf { it.isNotEmpty() }?.let { meta += it }
    if (!item.installed) {
      meta += Formatter.formatShortFileSize(this, item.file.length())
    }
    val subtitle = "${meta.joinToString(" · ")}\n${item.name}"
    with(page.ui) {
      val image = if (item.installed) R.drawable.ic_add_module else R.drawable.ic_file_archive
      val tint = if (item.installed) style.violet else style.blue
      val surface = if (item.installed) style.lilac else style.ice
      page.item(
        row(
          fileRow.title,
          subtitle,
          image,
          tint,
          surface,
          end = moreActions { showFileDetails(fileRow) },
          click = {
            if (item.installed) showFileDetails(fileRow) else startDownloadInstall(item)
          },
        ),
      )
    }
  }

  private fun renderCatalogRow(catalogRow: Row.CatalogRow) {
    val entry = catalogRow.entry
    val meta = mutableListOf<String>()
    meta += "v${entry.version}"
    meta += Formatter.formatShortFileSize(this, entry.size)
    if (catalogRow.updateAvailable) {
      meta += getString(R.string.ws_template_update_available)
    } else if (catalogRow.installed != null) {
      meta += getString(R.string.ws_installed)
    }
    if (catalogRow.fromCache) {
      meta += getString(R.string.ws_cache)
    }
    val subtitle =
      if (entry.description.isBlank()) {
        "${meta.joinToString(" · ")}\n${entry.fileName}"
      } else {
        "${entry.description}\n${meta.joinToString(" · ")} · ${entry.fileName}"
      }
    with(page.ui) {
      page.item(
        row(
          catalogRow.title,
          subtitle,
          R.drawable.ic_download,
          style.violet,
          style.lilac,
          end = moreActions { showCatalogDetails(catalogRow) },
          click = { showCatalogDetails(catalogRow) },
        ),
      )
    }
  }

  private fun showFileDetails(fileRow: Row.FileRow) {
    val item = fileRow.item
    with(page.ui) {
      sheet(fileRow.title, item.name, R.drawable.ic_add_module) { dialog ->
        addView(detail(getString(R.string.ws_template_file_location, item.file.absolutePath)))
        addView(
          detail(
            getString(
              if (item.provenance == TemplateProvenance.PLUGIN) {
                R.string.ws_template_provenance_plugin
              } else {
                R.string.ws_template_provenance_user
              },
            ),
          ),
        )
        if (fileRow.details.isEmpty()) {
          addView(detail(getString(R.string.ws_template_no_details)))
          item.templates.forEach { template ->
            addView(
              detail(template.templateNameStr.ifBlank { getString(R.string.ws_template_unnamed) }),
            )
          }
        } else {
          fileRow.details.forEach { descriptor ->
            addView(detail(descriptor.detailText(getString(R.string.ws_template_unnamed))))
          }
        }
        if (item.installed) {
          addView(
            action(R.string.plugin_uninstall) {
              dialog.dismiss()
              confirmUninstall(item, fileRow.title)
            },
          )
        } else {
          addView(
            action(R.string.ws_install_template) {
              dialog.dismiss()
              startDownloadInstall(item)
            },
          )
          addView(
            action(R.string.ws_delete_download) {
              dialog.dismiss()
              confirmDeleteDownload(item, fileRow.title)
            },
          )
        }
      }
    }
  }

  private fun showCatalogDetails(catalogRow: Row.CatalogRow) {
    val entry = catalogRow.entry
    with(page.ui) {
      sheet(
        entry.name,
        entry.fileName,
        R.drawable.ic_download,
        if (catalogRow.updateAvailable) R.string.ws_update_template else R.string.ws_download,
        { downloadAndInstallFromCatalog(catalogRow) },
      ) { _ ->
        addView(detail(entry.description.ifBlank { getString(R.string.ws_template_no_details) }))
        addView(
          detail(
            "v${entry.version} · " +
              Formatter.formatShortFileSize(this@TemplateManagerActivity, entry.size),
          ),
        )
        if (catalogRow.installed != null) {
          addView(detail(getString(R.string.ws_installed)))
        }
        if (catalogRow.updateAvailable) {
          addView(detail(getString(R.string.ws_update_note)))
        }
        if (catalogRow.fromCache) {
          addView(detail(getString(R.string.ws_cache)))
        }
      }
    }
  }

  private fun confirmUninstall(
    item: CgtFileItem,
    title: String,
  ) {
    with(page.ui) {
      sheet(
        getString(R.string.ws_remove, title),
        item.name,
        R.drawable.ic_add_module,
        R.string.plugin_uninstall,
        {
          lifecycleScope.launch {
            templateRepository
              .uninstallTemplate(item)
              .onSuccess { toast(getString(R.string.template_uninstalled)) }
              .onFailure { failed(it) }
            refresh()
          }
        },
      ) {
        addView(detail(getString(R.string.ws_template_note)))
      }
    }
  }

  private fun confirmDeleteDownload(
    item: CgtFileItem,
    title: String,
  ) {
    with(page.ui) {
      sheet(
        getString(R.string.ws_delete_download_title, item.name),
        title,
        R.drawable.ic_delete,
        R.string.ws_delete_download,
        {
          lifecycleScope.launch {
            templateRepository
              .deleteDownloadFile(item)
              .onSuccess { toast(getString(R.string.ws_download_deleted)) }
              .onFailure { failed(it) }
            refresh()
          }
        },
      ) {
        addView(detail(getString(R.string.ws_delete_download_note)))
      }
    }
  }

  private fun downloadAndInstallFromCatalog(catalogRow: Row.CatalogRow) {
    if (downloading) {
      toast(getString(R.string.ws_loading))
      return
    }
    downloading = true
    lifecycleScope.launch {
      var downloaded: File? = null
      try {
        val entry = catalogRow.entry
        val fileName =
          TemplatePackageVerifier.sanitizeBaseName(entry.fileName)
            ?: throw IllegalArgumentException("Invalid template file name: ${entry.fileName}")
        // 唯一临时名：确认弹窗是挂起的，同一目录项再次下载不会与上一次共用 dest。
        val dest = File.createTempFile("download-$fileName-", ".cgt", stagingDir)
        val file =
          withContext(Dispatchers.IO) { catalog.downloadTemplate(entry, dest) }.getOrThrow()
        downloaded = file
        val targetName = catalogRow.installed?.name ?: entry.fileName
        downloading = false
        val owned = file
        downloaded = null
        prepareAndPromptInstall(owned, targetName)
      } catch (e: CancellationException) {
        downloaded?.delete()
        throw e
      } catch (e: Exception) {
        downloaded?.delete()
        failed(e)
      } finally {
        downloading = false
      }
    }
  }

  private fun startDownloadInstall(item: CgtFileItem) {
    if (installing) return
    lifecycleScope.launch {
      val staged =
        try {
          withContext(Dispatchers.IO) { copyToStaging(item.file, "download-") }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          failed(e)
          return@launch
        }
      prepareAndPromptInstall(staged, item.name)
    }
  }

  private fun importFromUri(uri: Uri) {
    lifecycleScope.launch {
      var staged: File? = null
      try {
        val (file, name) =
          withContext(Dispatchers.IO) {
            val name = queryDisplayName(uri) ?: "template.cgt"
            val dest = File.createTempFile("import-", ".cgt", stagingDir)
            try {
              val input =
                contentResolver.openInputStream(uri)
                  ?: throw IOException("Cannot open $uri")
              input.use { source ->
                dest.outputStream().use { output -> source.copyTo(output) }
              }
              dest to name
            } catch (e: Exception) {
              dest.delete()
              throw e
            }
          }
        staged = file
        staged = null
        prepareAndPromptInstall(file, name)
      } catch (e: CancellationException) {
        staged?.delete()
        throw e
      } catch (e: Exception) {
        staged?.delete()
        failed(e)
      }
    }
  }

  private fun queryDisplayName(uri: Uri): String? {
    val fromPath = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
    if (uri.scheme == "file") return fromPath
    val queried =
      runCatching {
        contentResolver
          .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
          ?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
          }?.takeIf { it.isNotBlank() }
      }.getOrNull()
    return listOfNotNull(queried, fromPath).firstOrNull {
      it.endsWith(".cgt", ignoreCase = true)
    } ?: queried ?: fromPath
  }

  private fun copyToStaging(
    source: File,
    prefix: String,
  ): File {
    val dest = File.createTempFile(prefix, ".cgt", stagingDir)
    try {
      source.inputStream().use { input ->
        dest.outputStream().use { output -> input.copyTo(output) }
      }
      return dest
    } catch (e: Exception) {
      dest.delete()
      throw e
    }
  }

  private suspend fun prepareAndPromptInstall(
    candidate: File,
    rawName: String,
  ) {
    val prepared =
      try {
        collectionRepository.prepareInstall(candidate, rawName)
      } catch (e: CancellationException) {
        candidate.delete()
        throw e
      }
    val result = prepared.getOrNull()
    if (result == null) {
      val error = prepared.exceptionOrNull()
      candidate.delete()
      toast(
        getString(
          R.string.ws_template_invalid_collection,
          failureReason(error),
        ),
      )
      return
    }
    if (result.collision == null) {
      val confirmed =
        try {
          with(page.ui) {
            confirm(
              getString(R.string.ws_install_template_title),
              result.candidate.name,
              R.drawable.ic_add_module,
              R.string.ws_install,
            ) {
              addView(
                detail(
                  getString(
                    R.string.ws_template_contains,
                    result.info.templateNames.joinToString(", "),
                  ),
                ),
              )
              addView(
                detail(
                  getString(R.string.ws_template_file_location, result.candidate.name),
                ),
              )
              addView(detail(getString(R.string.ws_template_note)))
            }
          }
        } catch (e: CancellationException) {
          result.candidate.delete()
          throw e
        }
      if (!confirmed) {
        result.candidate.delete()
        return
      }
      installPrepared(result.candidate, result.baseName, overwrite = false)
    } else {
      showConflictSheet(result)
    }
  }

  private fun showConflictSheet(prepared: PreparedTemplateInstall) {
    var handled = false
    var closed = false
    val field =
      TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedStyle)
        .apply { hint = getString(R.string.ws_template_name) }
    val edit =
      TextInputEditText(field.context).apply {
        setText(prepared.suggestedBaseName ?: prepared.baseName)
        isSingleLine = true
      }
    field.addView(edit)
    page.ui.style.field(field)
    val sheet =
      with(page.ui) {
        sheet(
          getString(R.string.ws_template_conflict_title),
          prepared.candidate.name,
          R.drawable.ic_add_module,
          R.string.ws_overwrite,
          {
            if (!handled && !closed) {
              handled = true
              lifecycleScope.launch {
                installPrepared(prepared.candidate, prepared.baseName, overwrite = true)
              }
            }
          },
        ) { dialog ->
          addView(
            detail(
              getString(
                R.string.ws_template_conflict_note,
                prepared.collision ?: prepared.baseName,
              ),
            ),
          )
          addView(
            detail(
              getString(
                R.string.ws_template_contains,
                prepared.info.templateNames.joinToString(", "),
              ),
            ),
          )
          addView(
            label(getString(R.string.ws_template_rename_hint), 14, style.ink).apply {
              setPadding(0, dp(10), 0, 0)
            },
          )
          addView(
            field,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) },
          )
          addView(
            button(R.string.ws_rename_install, primary = false) {
              if (handled || closed) return@button
              val normalized =
                TemplateCollectionNaming.normalize(edit.text?.toString().orEmpty())
              if (normalized == null) {
                field.error = getString(R.string.ws_template_name_invalid)
                return@button
              }
              lifecycleScope.launch {
                val existing = collectionRepository.findExistingCollision(normalized)
                if (handled || closed) return@launch
                if (existing != null) {
                  field.error = getString(R.string.ws_template_name_exists, existing)
                  return@launch
                }
                handled = true
                dialog.dismiss()
                installPrepared(prepared.candidate, normalized, overwrite = false)
              }
            },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) },
          )
        }
      }
    sheet.setOnDismissListener {
      closed = true
      if (!handled) {
        prepared.candidate.delete()
        refresh()
      }
    }
  }

  private suspend fun installPrepared(
    candidate: File,
    baseName: String,
    overwrite: Boolean,
  ) {
    if (installing) {
      candidate.delete()
      return
    }
    installing = true
    val result: Result<Unit> =
      try {
        collectionRepository.installCollection(candidate, baseName, overwrite)
      } catch (e: CancellationException) {
        candidate.delete()
        installing = false
        throw e
      } catch (e: Exception) {
        Result.failure(e)
      }
    candidate.delete()
    installing = false
    result
      .onSuccess {
        toast(
          getString(
            if (overwrite) R.string.ws_template_updated else R.string.ws_template_installed,
          ),
        )
      }.onFailure { failed(it) }
    refresh()
  }

  private fun failed(error: Throwable) = toast(getString(R.string.plugin_operation_failed, error.message.orEmpty()))

  private fun failureReason(error: Throwable?): String = error?.message?.takeIf { it.isNotBlank() } ?: error?.javaClass?.simpleName ?: ""

  private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
