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
import android.text.format.Formatter
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.tom.rv2ide.R
import com.tom.rv2ide.app.EdgeToEdgeIDEActivity
import com.tom.rv2ide.cloudbuild.GitHubActionsClient
import com.tom.rv2ide.documentation.OffDeviceRequests
import com.tom.rv2ide.fragments.GithubLoginWebDialogFragment
import com.tom.rv2ide.github.GitHubTokenStore
import com.tom.rv2ide.plugins.publish.GitHubApi
import com.tom.rv2ide.plugins.publish.GitHubAuth
import com.tom.rv2ide.plugins.publish.PluginPublisher
import com.tom.rv2ide.plugins.publish.PluginReview
import com.tom.rv2ide.preferences.dialogFieldColumn
import com.tom.rv2ide.ui.WorkspacePage
import com.tom.rv2ide.utils.DialogUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.File

/**
 * 插件投稿页：GitHub 登录（Device Flow）→ 选 `.cgp` 本地预检 → fork + 提交 PR；
 * 有上游仓库 push 权限的维护者可从这里进入 [PluginReviewActivity] 审核队列。
 */
class PluginSubmissionActivity : EdgeToEdgeIDEActivity() {
  private val log = LoggerFactory.getLogger(PluginSubmissionActivity::class.java)
  private lateinit var page: WorkspacePage
  private var loginName: String? = null
  private var hasToken = false
  private var canReview = false
  private var loginJob: Job? = null
  private var submitJob: Job? = null
  private var pickInFlight = false
  private val picker =
    registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      if (uri != null) onPicked(uri)
    }

  override fun bindLayout(): View {
    page =
      WorkspacePage(
        this,
        R.string.plugin_submission_title,
        R.string.plugin_market_search,
        ::render,
      )
    with(page.ui) {
      page.header.addView(icon(R.drawable.ic_refresh, R.string.plugin_reload) { refresh() })
      page.footer(R.string.plugin_submission_pick, R.drawable.ic_add_module) { pickAndSubmit() }
    }
    return page.root
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    refresh()
  }

  private fun refresh() {
    val token = GitHubTokenStore.token(this)
    hasToken = token != null
    loginName = GitHubTokenStore.login(this)
    render()
    lifecycleScope.launch {
      // 统一登录可能来自云编译（只存 token，没有 login）：按需用 /user 补全并回存，
      // 让界面能显示用户名、投稿也无需再查。
      if (token != null && loginName == null) {
        val resolved =
          withContext(Dispatchers.IO) { runCatching { GitHubApi.whoAmI(token) }.getOrNull()?.getOrNull() }
        if (resolved != null) {
          loginName = resolved
          withContext(Dispatchers.IO) {
            GitHubTokenStore.save(
              this@PluginSubmissionActivity,
              token,
              resolved,
              GitHubTokenStore.scopes(this@PluginSubmissionActivity) ?: GitHubAuth.SCOPE,
            )
          }
        }
      }
      canReview =
        if (token != null) {
          withContext(Dispatchers.IO) { PluginReview.canReview(this@PluginSubmissionActivity) }
        } else {
          false
        }
      render()
    }
  }

  private fun render() =
    with(page.ui) {
      page.list.removeAllViews()
      page.count.text = ""
      val query = page.query

      fun visible(vararg values: String) = query.isEmpty() || values.any { it.contains(query, true) }

      if (visible(getString(R.string.plugin_submission_account), loginName.orEmpty())) {
        page.item(
          row(
            getString(R.string.plugin_submission_account),
            when {
              !hasToken -> getString(R.string.plugin_submission_not_logged_in)
              loginName != null -> getString(R.string.plugin_submission_logged_in, loginName)
              else -> getString(R.string.plugin_submission_logged_in_no_name)
            },
            R.drawable.ic_extensions,
            style.violet,
            style.lilac,
          ) {
            if (!hasToken) startLogin() else confirmLogout()
          },
        )
      }

      if (canReview && visible(getString(R.string.plugin_review_entry))) {
        page.item(
          row(
            getString(R.string.plugin_review_entry),
            getString(R.string.plugin_review_entry_sub),
            R.drawable.ic_comment,
            style.ok,
            style.mint,
          ) {
            startActivity(Intent(this@PluginSubmissionActivity, PluginReviewActivity::class.java))
          },
        )
      }
    }

  private fun pickAndSubmit() {
    if (submitJob?.isActive == true || pickInFlight) {
      toast(getString(R.string.plugin_submission_in_progress))
      return
    }
    if (!GitHubTokenStore.isLoggedIn(this)) {
      toast(getString(R.string.plugin_submission_need_login))
      return
    }
    picker.launch(arrayOf("*/*"))
  }

  private fun confirmLogout() {
    lifecycleScope.launch {
      val confirmed =
        page.ui.confirm(
          getString(R.string.plugin_submission_logout),
          loginName?.let { "@$it" } ?: "",
          R.drawable.ic_extensions,
          R.string.plugin_submission_logout_confirm,
        ) {
          addView(page.ui.detail(getString(R.string.plugin_submission_logout_note)))
        }
      if (confirmed) {
        GitHubTokenStore.clear(this@PluginSubmissionActivity)
        toast(getString(R.string.plugin_submission_logged_out))
        refresh()
      }
    }
  }

  private fun startLogin() {
    if (loginJob?.isActive == true) return
    loginJob =
      lifecycleScope.launch {
        var web: GithubLoginWebDialogFragment? = null
        try {
          val raw =
            withContext(Dispatchers.IO) {
              GitHubActionsClient.requestDeviceCode(GitHubAuth.CLIENT_ID, GitHubAuth.SCOPE)
            }
          val code =
            GitHubAuth.DeviceCode(
              userCode = raw.userCode,
              deviceCode = raw.deviceCode,
              verificationUri = raw.verificationUri,
              expiresInSec = raw.expiresInSeconds.toLong().coerceAtLeast(60),
              intervalSec = raw.interval.toLong().coerceAtLeast(1),
            )
          val dialog = GithubLoginWebDialogFragment.newInstance(raw)
          web = dialog
          dialog.onDismissAction = { loginJob?.cancel() }
          dialog.show(supportFragmentManager, GithubLoginWebDialogFragment.TAG)
          val token = GitHubAuth.pollAccessToken(code).getOrThrow()
          val login = GitHubApi.whoAmI(token).getOrThrow()
          val saved = GitHubTokenStore.save(this@PluginSubmissionActivity, token, login, GitHubAuth.SCOPE)
          // 成功关闭弹窗不能触发 onDismissAction 取消当前协程（后续还有 toast/refresh）。
          dialog.onDismissAction = null
          (supportFragmentManager.findFragmentByTag(GithubLoginWebDialogFragment.TAG) as? DialogFragment)
            ?.dismissAllowingStateLoss()
          if (saved) {
            toast(getString(R.string.plugin_submission_login_success, login))
          } else {
            toast(getString(R.string.plugin_submission_save_failed))
          }
          refresh()
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          web?.onDismissAction = null
          (supportFragmentManager.findFragmentByTag(GithubLoginWebDialogFragment.TAG) as? DialogFragment)
            ?.dismissAllowingStateLoss()
          log.warn("GitHub device flow login failed", e)
          toast(getString(R.string.plugin_submission_login_failed, e.message.orEmpty()))
        }
      }
  }

  private fun onPicked(uri: Uri) {
    if (submitJob?.isActive == true || pickInFlight) return
    pickInFlight = true
    lifecycleScope.launch {
      var temp: File? = null
      var handedOff = false
      try {
        val (file, name) =
          withContext(Dispatchers.IO) {
            val display =
              contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
                ?.takeIf { it.isNotBlank() } ?: "plugin.cgp"
            val target = File.createTempFile("submit-", ".cgp", cacheDir)
            temp = target
            contentResolver.openInputStream(uri)?.use { input ->
              target.outputStream().use { output -> input.copyTo(output) }
            } ?: error("无法读取所选文件")
            target to display
          }
        val pkg =
          withContext(Dispatchers.IO) {
            PluginPublisher.readPackage(file, name).getOrThrow()
          }
        val published =
          withContext(Dispatchers.IO) {
            PluginPublisher.publishedVersion(this@PluginSubmissionActivity, pkg.manifest.id)
          }
        val problem =
          PluginPublisher.preflight(
            pkg.manifest,
            listOf("plugin.json", pkg.packageName),
            published,
            pkg.totalBytes,
          )
        if (problem != null) {
          with(page.ui) {
            sheet(
              getString(R.string.plugin_submission_invalid_title),
              pkg.manifest.name,
              R.drawable.ic_add_module,
            ) {
              addView(detail(problem, true))
            }
          }
          return@launch
        }
        val m = pkg.manifest
        val confirmed =
          with(page.ui) {
            val detailText =
              getString(
                R.string.plugin_submission_confirm_detail,
                m.name,
                m.version,
                m.id,
                m.author,
                pkg.packageName,
                Formatter.formatShortFileSize(this@PluginSubmissionActivity, pkg.totalBytes),
              )
            val publishNote =
              if (published != null) {
                getString(R.string.plugin_submission_version_ok, published)
              } else {
                getString(R.string.plugin_submission_first_publish)
              }
            confirm(
              getString(R.string.plugin_submission_confirm_title),
              "${m.name} ${m.version}",
              R.drawable.ic_add_module,
              R.string.plugin_submission_confirm,
            ) {
              addView(detail(detailText))
              addView(detail(publishNote))
              addView(detail(getString(R.string.plugin_submission_confirm_note), true))
            }
          }
        if (!confirmed) return@launch
        handedOff = true
        doSubmit(file, name)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        toast(getString(R.string.plugin_submission_invalid, e.message.orEmpty()))
      } finally {
        pickInFlight = false
        if (!handedOff) temp?.delete()
      }
    }
  }

  private fun doSubmit(
    file: File,
    name: String,
  ) {
    submitJob =
      lifecycleScope.launch {
        val progress = SubmissionProgress(this@PluginSubmissionActivity)
        progress.show()
        try {
          val outcome =
            PluginPublisher
              .publish(this@PluginSubmissionActivity, file, name) { stage ->
                runOnUiThread {
                  if (!isFinishing && !isDestroyed) progress.setStatus(stage)
                }
              }.getOrThrow()
          progress.dismiss()
          page.ui.sheet(
            getString(
              if (outcome.prExisted) {
                R.string.plugin_submission_done_existing
              } else {
                R.string.plugin_submission_done
              },
            ),
            outcome.prUrl,
            R.drawable.ic_open_external,
            R.string.plugin_submission_open_pr,
            {
              OffDeviceRequests.openWithConsent(this@PluginSubmissionActivity, outcome.prUrl)
            },
          ) {
            addView(page.ui.detail(outcome.prUrl))
          }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          log.warn("Plugin submission failed", e)
          toast(getString(R.string.plugin_submission_failed, e.message.orEmpty()))
        } finally {
          progress.dismiss()
          file.delete()
        }
      }
  }

  /** 提交投稿时的进度对话框（步骤文案 + 不确定进度条）。 */
  private class SubmissionProgress(
    private val context: PluginSubmissionActivity,
  ) {
    private val status =
      TextView(context).apply {
        text = context.getString(R.string.plugin_submission_submitting)
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
      }
    private val dialog =
      DialogUtils
        .newMaterialDialogBuilder(context)
        .setTitle(context.getString(R.string.plugin_submission_title))
        .setView(
          dialogFieldColumn(
            context,
            LinearProgressIndicator(context).apply { isIndeterminate = true },
            status,
          ),
        ).setCancelable(false)
        .create()

    fun show() {
      dialog.show()
    }

    fun dismiss() {
      if (dialog.isShowing) dialog.dismiss()
    }

    fun setStatus(text: String) {
      status.text = text
    }
  }

  private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
