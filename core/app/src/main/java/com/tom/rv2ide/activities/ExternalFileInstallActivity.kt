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
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.tom.rv2ide.R
import com.tom.rv2ide.app.EdgeToEdgeIDEActivity
import com.tom.rv2ide.templates.android.TemplateRegistry
import com.tom.rv2ide.templates.manager.PreparedTemplateInstall
import com.tom.rv2ide.templates.manager.TemplateCollectionNaming
import com.tom.rv2ide.templates.manager.TemplateCollectionRepositoryImpl
import com.tom.rv2ide.templates.manager.prepareInstall
import com.tom.rv2ide.ui.WorkspaceViews
import com.tom.rv2ide.utils.Environment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * 06 阶段 2：接收外部 `.cgt` VIEW Intent（`content://`/`file://`），复制到暂存文件后复用
 * `TemplateCollectionRepository` 的校验/冲突/覆盖或重命名/安装语义；取消或完成后清理暂存文件。
 */
class ExternalFileInstallActivity : EdgeToEdgeIDEActivity() {
  private lateinit var ui: WorkspaceViews
  private lateinit var repository: TemplateCollectionRepositoryImpl
  private lateinit var dialog: BottomSheetDialog
  private var requestGeneration = 0
  private var pendingTemp: File? = null
  private var dialogVisible = false
  private var installing = false
  private var closing = false

  private val templatesDir: File
    get() = Environment.TEMPLATES_DIR ?: File(filesDir, "templates").also { it.mkdirs() }

  private val stagingDir: File
    get() =
      (Environment.TEMPLATES_STAGING_DIR ?: File(cacheDir, "template-staging")).also {
        it.mkdirs()
      }

  override fun bindLayout(): View {
    ui = WorkspaceViews(this)
    repository = TemplateCollectionRepositoryImpl(templatesDir) { TemplateRegistry.reloadExternal() }
    return FrameLayout(this).apply { setBackgroundColor(ui.style.page) }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    handleIncoming(intent)
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleIncoming(intent)
  }

  private fun handleIncoming(intent: Intent?) {
    if (installing) return
    val uri = intent?.data
    if (uri == null) {
      toast(getString(R.string.ws_template_invalid_incoming))
      finishCleanly()
      return
    }
    val generation = ++requestGeneration
    dismissDialogSilently()
    pendingTemp?.delete()
    pendingTemp = null

    lifecycleScope.launch {
      var copied: File? = null
      try {
        val (file, displayName) = withContext(Dispatchers.IO) { stageIncoming(uri) }
        copied = file
        if (generation != requestGeneration) {
          file.delete()
          return@launch
        }

        val preparedResult = repository.prepareInstall(file, displayName)
        if (generation != requestGeneration) {
          file.delete()
          return@launch
        }
        val prepared = preparedResult.getOrNull()
        if (prepared == null) {
          val error = preparedResult.exceptionOrNull()
          file.delete()
          toast(
            getString(
              R.string.ws_template_invalid_collection,
              error?.message?.takeIf { it.isNotBlank() }
                ?: error?.javaClass?.simpleName
                ?: "",
            ),
          )
          finishCleanly()
          return@launch
        }
        copied = null
        pendingTemp = prepared.candidate
        if (prepared.collision == null) {
          showInstallConfirm(prepared, generation)
        } else {
          showNameConflict(prepared, generation)
        }
      } catch (e: CancellationException) {
        copied?.delete()
        throw e
      } catch (e: Exception) {
        copied?.delete()
        if (generation == requestGeneration) {
          toast(getString(R.string.template_install_failed, e.message.orEmpty()))
          finishCleanly()
        }
      }
    }
  }

  private fun stageIncoming(uri: Uri): Pair<File, String> {
    val displayName =
      resolveDisplayName(uri) ?: throw IllegalArgumentException("Missing file name")
    require(displayName.endsWith(".cgt", ignoreCase = true)) {
      "Unsupported file: $displayName"
    }
    val declared = querySize(uri)
    if (declared != null && declared > MAX_INCOMING_BYTES) {
      throw IllegalArgumentException("Template file is too large: $declared bytes")
    }
    val file = File.createTempFile("external-", ".cgt", stagingDir)
    try {
      val input =
        contentResolver.openInputStream(uri)
          ?: throw IOException("Cannot open $uri")
      input.use { source ->
        file.outputStream().use { dest ->
          val buffer = ByteArray(64 * 1024)
          var total = 0L
          while (true) {
            val read = source.read(buffer)
            if (read < 0) break
            total += read
            if (total > MAX_INCOMING_BYTES) {
              throw IllegalArgumentException(
                "Template file is too large (limit ${MAX_INCOMING_BYTES / 1024 / 1024} MB)",
              )
            }
            dest.write(buffer, 0, read)
          }
        }
      }
      return file to displayName
    } catch (e: Exception) {
      file.delete()
      throw e
    }
  }

  private fun querySize(uri: Uri): Long? =
    runCatching {
      contentResolver
        .query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
        ?.use { cursor ->
          if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
        }
    }.getOrNull()

  private fun resolveDisplayName(uri: Uri): String? {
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

  private fun showInstallConfirm(
    prepared: PreparedTemplateInstall,
    generation: Int,
  ) {
    var handled = false
    val sheet =
      with(ui) {
        sheet(
          getString(R.string.ws_install_template_title),
          prepared.candidate.name,
          R.drawable.ic_add_module,
          R.string.ws_install,
          {
            if (!handled) {
              handled = true
              pendingTemp = null
              install(prepared.candidate, prepared.baseName, overwrite = false)
            }
          },
        ) { _ ->
          addView(
            detail(
              getString(
                R.string.ws_template_contains,
                prepared.info.templateNames.joinToString(", "),
              ),
            ),
          )
          addView(detail(getString(R.string.ws_template_file_location, prepared.candidate.name)))
          addView(detail(getString(R.string.ws_template_note)))
        }
      }
    dialog = sheet
    dialogVisible = true
    sheet.setOnDismissListener {
      if (dialog === sheet) dialogVisible = false
      if (!handled && generation == requestGeneration) {
        cleanupPending()
        finishCleanly()
      }
    }
  }

  private fun showNameConflict(
    prepared: PreparedTemplateInstall,
    generation: Int,
  ) {
    var handled = false
    val field =
      TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedStyle)
        .apply { hint = getString(R.string.ws_template_name) }
    val edit =
      TextInputEditText(field.context).apply {
        setText(prepared.suggestedBaseName ?: prepared.baseName)
        isSingleLine = true
      }
    field.addView(edit)
    ui.style.field(field)

    val sheet =
      with(ui) {
        sheet(
          getString(R.string.ws_template_conflict_title),
          prepared.candidate.name,
          R.drawable.ic_add_module,
          R.string.ws_overwrite,
          {
            if (!handled) {
              handled = true
              pendingTemp = null
              install(prepared.candidate, prepared.baseName, overwrite = true)
            }
          },
        ) { sheetDialog ->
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
              if (handled || closing || generation != requestGeneration) return@button
              val normalized = TemplateCollectionNaming.normalize(edit.text?.toString().orEmpty())
              if (normalized == null) {
                field.error = getString(R.string.ws_template_name_invalid)
                return@button
              }
              lifecycleScope.launch {
                val existing = repository.findExistingCollision(normalized)
                if (generation != requestGeneration || handled || closing) return@launch
                if (existing != null) {
                  field.error = getString(R.string.ws_template_name_exists, existing)
                  return@launch
                }
                handled = true
                pendingTemp = null
                sheetDialog.dismiss()
                install(prepared.candidate, normalized, overwrite = false)
              }
            },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) },
          )
        }
      }
    dialog = sheet
    dialogVisible = true
    sheet.setOnDismissListener {
      if (dialog === sheet) dialogVisible = false
      if (!handled && generation == requestGeneration) {
        cleanupPending()
        finishCleanly()
      }
    }
  }

  private fun install(
    file: File,
    baseName: String,
    overwrite: Boolean,
  ) {
    if (installing) return
    installing = true
    lifecycleScope.launch {
      var result: Result<Unit> = Result.success(Unit)
      try {
        result = repository.installCollection(file, baseName, overwrite)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        result = Result.failure(e)
      } finally {
        file.delete()
        installing = false
      }
      result
        .onSuccess { toast(getString(R.string.ws_template_installed)) }
        .onFailure { toast(getString(R.string.template_install_failed, it.message.orEmpty())) }
      finishCleanly()
    }
  }

  private fun cleanupPending() {
    pendingTemp?.delete()
    pendingTemp = null
  }

  private fun dismissDialogSilently() {
    if (!dialogVisible) return
    val current = dialog
    dialogVisible = false
    current.setOnDismissListener(null)
    current.setOnCancelListener(null)
    if (current.isShowing) current.dismiss()
  }

  private fun finishCleanly() {
    if (closing || isFinishing || isDestroyed) return
    closing = true
    dismissDialogSilently()
    cleanupPending()
    finish()
  }

  private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

  override fun onDestroy() {
    if (!isChangingConfigurations) {
      dismissDialogSilently()
      cleanupPending()
    }
    super.onDestroy()
  }

  private companion object {
    /** 外部 `.cgt` 归档大小硬上限：防导出的 VIEW intent 被任意 App 反复投递打满私有存储。 */
    const val MAX_INCOMING_BYTES = 200L * 1024 * 1024
  }
}
