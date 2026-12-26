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

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.tom.rv2ide.R
import com.tom.rv2ide.app.EdgeToEdgeIDEActivity
import com.tom.rv2ide.documentation.DocumentationDbInstaller
import com.tom.rv2ide.documentation.DocumentationDbInstaller.InstallStatus
import com.tom.rv2ide.documentation.DocumentationDbUpdater
import com.tom.rv2ide.documentation.DocumentationRequestInterceptor
import com.tom.rv2ide.documentation.OffDeviceRequests
import com.tom.rv2ide.documentation.documentationUpdateMessageRes
import com.tom.rv2ide.localWebServer.DocumentationWebServer
import com.tom.rv2ide.ui.WorkspacePage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

/**
 * 应用内离线帮助页（04 Phase 1/2）：WebView 加载 `http://localhost:6174/i/index.html`，
 * 请求经 [DocumentationRequestInterceptor] 从 `documentation.db` 读取，不访问网络。
 *
 * <p>Phase 2 传输与安全：
 * - 未拦截的请求（`/pr/` 调试端点、未知路径、`AndroidCodeStudio.nointercept` 哨兵）回退到
 *   [DocumentationWebServer] 的本地 HTTP 服务器；
 * - 站外请求由 [OffDeviceRequests.block] 返回空 204；点击外链走 [OffDeviceRequests.openWithConsent]
 *   确认框；加载前 [OffDeviceRequests.keepOnDevice] 关闭 Safe Browsing 并接管 ServiceWorker。
 */
class HelpActivity : EdgeToEdgeIDEActivity() {
  companion object {
    const val EXTRA_BUILD_GUIDE = "build_guide"
    const val EXTRA_CONTENT_URL = "content_url"
    const val EXTRA_CONTENT_TITLE = "content_title"

    /** 从 tooltip 等入口打开指定文档 URL（通常是 `http://localhost:6174/i/...`）。 */
    @JvmStatic
    fun launch(
      context: Context,
      url: String,
      title: String,
    ) {
      val intent =
        Intent(context, HelpActivity::class.java)
          .putExtra(EXTRA_CONTENT_URL, url)
          .putExtra(EXTRA_CONTENT_TITLE, title)
      if (context !is android.app.Activity) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      context.startActivity(intent)
    }
  }

  private val log = LoggerFactory.getLogger(HelpActivity::class.java)

  private var webView: WebView? = null

  private lateinit var page: WorkspacePage
  private var installing = false
  private var checkingUpdate = false
  private var updateState: UpdateState? = null
  private val documentBack =
    onBackPressedDispatcher.addCallback(this, enabled = false) {
      val web = webView ?: return@addCallback
      if (web.canGoBack()) {
        web.goBack()
      } else {
        closeDocument()
        page.panel.isVisible = true
        isEnabled = false
      }
    }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    DocumentationWebServer.ensureStarted(applicationContext)
    val buildGuide = intent.getBooleanExtra(EXTRA_BUILD_GUIDE, false)
    val contentUrl = intent.getStringExtra(EXTRA_CONTENT_URL)
    if (DocumentationRequestInterceptor.shared() == null) {
      installDocs(buildGuide, contentUrl)
    } else {
      when {
        contentUrl != null -> openDocumentUrl(contentUrl)
        buildGuide -> openDocument("build-run.html")
      }
    }
  }

  private fun installDocs(
    buildGuide: Boolean = false,
    contentUrl: String? = null,
  ) {
    if (installing || checkingUpdate) return
    installing = true
    renderHelp()
    lifecycleScope.launch {
      withContext(Dispatchers.IO) { DocumentationDbInstaller.ensureInstalled(applicationContext) }
      installing = false
      renderHelp()
      if (DocumentationRequestInterceptor.shared() != null) {
        when {
          contentUrl != null -> openDocumentUrl(contentUrl)
          buildGuide -> openDocument("build-run.html")
        }
      }
    }
  }

  override fun bindLayout(): View {
    page = WorkspacePage(this, R.string.ws_help, R.string.ws_help_search, ::renderHelp)
    intent.getStringExtra(EXTRA_CONTENT_TITLE)?.let { title ->
      (page.header.getChildAt(1) as? TextView)?.text = title
    }
    page.summary.isVisible = false
    page.header.addView(page.ui.label(getString(R.string.ws_offline), 13, page.ui.style.ok))
    renderHelp()
    return page.root
  }

  private data class Guide(
    val title: Int,
    val note: Int,
    val image: Int,
    val tint: Int,
    val surface: Int,
    val noteArg: String? = null,
    val open: () -> Unit,
  )

  private data class UpdateState(
    val status: InstallStatus,
    val version: String?,
  )

  private fun noteText(guide: Guide): CharSequence =
    guide.noteArg?.let { getString(guide.note, it) } ?: getString(guide.note)

  private fun updateGuide(
    tint: Int,
    surface: Int,
  ): Guide {
    val state = updateState
    val (noteRes, arg) =
      when {
        checkingUpdate -> R.string.docdb_update_checking to null
        state == null -> R.string.docdb_update_summary to null
        else ->
          when (state.status) {
            InstallStatus.INSTALLED ->
              if (!state.version.isNullOrBlank()) (R.string.docdb_update_installed to state.version)
              else (R.string.docdb_update_installed_generic to null)
            InstallStatus.UP_TO_DATE ->
              if (!state.version.isNullOrBlank()) (R.string.docdb_update_uptodate to state.version)
              else (R.string.docdb_update_uptodate_generic to null)
            InstallStatus.DOWNLOAD_FAILED -> R.string.docdb_update_failed_download to null
            InstallStatus.VERIFY_FAILED -> R.string.docdb_update_failed_verify to null
            InstallStatus.INSTALL_FAILED -> R.string.docdb_update_failed_install to null
          }
      }
    return Guide(
        R.string.docdb_update_title,
        noteRes,
        R.drawable.ic_update,
        tint,
        surface,
        noteArg = arg,
    ) { checkForDocumentationUpdates() }
  }

  private fun renderHelp() =
    with(page.ui) {
      val offline = DocumentationRequestInterceptor.shared() != null
      page.header.getChildAt(2).isVisible = offline
      page.list.removeAllViews()
      val query = page.query

      fun group(
        title: Int,
        vararg links: Guide,
      ) {
        val matches =
          links.filter {
            getString(it.title).contains(query, true) || noteText(it).contains(query, true)
          }
        if (matches.isEmpty()) return
        page.list.addView(label(getString(title), bold = true).apply { setPadding(dp(2), dp(10), 0, dp(8)) })
        matches.forEachIndexed { index, link ->
          page.list.addView(
            row(
              getString(link.title),
              noteText(link),
              link.image,
              link.tint,
              link.surface,
              index == 0,
              index == matches.lastIndex,
              click = link.open,
            ),
          )
        }
      }
      if (offline) {
        if (query.isEmpty() || getString(R.string.ws_start).contains(query, true)) {
          page.item(
            column().apply {
              background = style.banner(R.drawable.workspace_guide)
              minimumHeight = dp(126)
              gravity = Gravity.CENTER_VERTICAL
              setPaddingRelative(dp(16), dp(14), dp(126), dp(14))
              addView(label(getString(R.string.ws_intro), 20, style.ink, true))
              addView(label(getString(R.string.ws_start), 14, style.hot, true).apply { setPadding(0, dp(14), 0, 0) })
              setOnClickListener { openDocument() }
            },
          )
        }
        group(
          R.string.ws_guides,
          Guide(R.string.ws_guide_start, R.string.ws_guide_start_sub, R.drawable.ic_docs, style.hot, style.tint) { openDocument("getting-started.html") },
          Guide(R.string.ws_guide_editor, R.string.ws_guide_editor_sub, R.drawable.ic_edit, style.ok, style.mint) { openDocument("editor.html") },
          Guide(R.string.ws_build, R.string.ws_build_sub, R.drawable.ic_run, style.hot, style.tint) { openDocument("build-run.html") },
          Guide(R.string.ws_terminal, R.string.ws_terminal_sub, R.drawable.ic_terminal, style.ok, style.mint) { openDocument("terminal.html") },
          Guide(R.string.ws_ai, R.string.ws_ai_sub, R.drawable.ic_ai_agent, style.violet, style.lilac) { openDocument("ai-agent.html") },
          Guide(R.string.ws_guide_plugins, R.string.ws_guide_plugins_sub, R.drawable.ic_extensions, style.violet, style.lilac) { openDocument("plugins.html") },
          Guide(R.string.ws_guide_templates, R.string.ws_guide_templates_sub, R.drawable.ic_folder, style.ok, style.mint) { openDocument("templates.html") },
          Guide(R.string.ws_guide_settings, R.string.ws_guide_settings_sub, R.drawable.ic_settings, style.hot, style.tint) { openDocument("settings.html") },
          Guide(R.string.ws_guide_faq, R.string.ws_guide_faq_sub, R.drawable.ic_info, style.muted, style.low) { openDocument("faq.html") },
        )
      }
      group(
        R.string.ws_docs,
        Guide(
          R.string.ws_local_docs,
          when {
            offline -> R.string.ws_local_sub
            installing -> R.string.ws_loading
            else -> R.string.ws_no_docs
          },
          R.drawable.ic_download,
          style.ok,
          style.mint,
        ) { if (offline) openDocument() else installDocs() },
        updateGuide(style.hot, style.tint),
        Guide(R.string.ws_web_docs, R.string.ws_browser, R.drawable.ic_open_external, style.muted, style.low) {
          OffDeviceRequests.openWithConsent(this@HelpActivity, "https://android-acs.dev/docs")
        },
      )
      if (page.list.childCount == 0) page.message(getString(R.string.ws_none))
    }

  /**
   * 检查离线文档更新（04 Phase 3）：在 IO 线程走 [DocumentationDbUpdater]（渠道顺序下载 →
   * sha256 校验 → 解压 → 版本比较/原子替换）；检查期间禁用重复点击并显示状态，结束后在列表
   * 副标题与 Toast 报告「已安装 / 已是最新 / 失败」。
   */
  private fun checkForDocumentationUpdates() {
    if (checkingUpdate || installing) return
    checkingUpdate = true
    renderHelp()
    lifecycleScope.launch {
      log.info("Checking for documentation updates")
      val result =
        withContext(Dispatchers.IO) {
          try {
            DocumentationDbUpdater.downloadAndInstall()
          } catch (e: Exception) {
            log.error("Documentation update check failed", e)
            DocumentationDbInstaller.InstallResult(
                installed = false,
                version = null,
                message = e.message ?: "Update check failed",
                status = InstallStatus.INSTALL_FAILED,
            )
          }
        }
      checkingUpdate = false
      val state = UpdateState(result.status, result.version)
      updateState = state
      log.info(
          "Documentation update check finished: status={}, version={}, message={}",
          result.status,
          result.version,
          result.message)
      if (result.installed) {
        // Reopen the database now so the next page lookup serves the new content.
        withContext(Dispatchers.IO) {
          DocumentationRequestInterceptor.shared()?.reload()
          DocumentationWebServer.reload()
        }
      }
      if (::page.isInitialized) renderHelp()
      Toast.makeText(this@HelpActivity, updateMessage(state), Toast.LENGTH_SHORT).show()
    }
  }

  private fun updateMessage(state: UpdateState): String {
    val res = documentationUpdateMessageRes(state.status, state.version)
    return if (!state.version.isNullOrBlank()) getString(res, state.version) else getString(res)
  }

  private fun openDocument(path: String = "index.html") {
    val filename =
      if (resources.configuration.locales[0].language == "zh") {
        path.removeSuffix(".html") + ".zh.html"
      } else {
        path
      }
    openDocumentUrl(DocumentationRequestInterceptor.INDEX_URL.substringBeforeLast('/') + "/" + filename)
  }

  private fun openDocumentUrl(url: String) {
    val web =
      WebView(this).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        webViewClient =
          object : WebViewClient() {
            private var loadStartedAt = 0L

            override fun onPageStarted(
              view: WebView?,
              url: String?,
              favicon: android.graphics.Bitmap?,
            ) {
              super.onPageStarted(view, url, favicon)
              loadStartedAt = SystemClock.elapsedRealtime()
            }

            override fun shouldInterceptRequest(
              view: WebView?,
              request: WebResourceRequest?,
            ): WebResourceResponse? =
              DocumentationRequestInterceptor.shared()?.intercept(request)
                ?: OffDeviceRequests.block(request)

            override fun shouldOverrideUrlLoading(
              view: WebView?,
              request: WebResourceRequest?,
            ): Boolean {
              val url = request?.url?.toString() ?: return false
              if (url.startsWith("http://localhost:6174/") ||
                url.startsWith("http://127.0.0.1:6174/")
              ) {
                return false
              }
              val scheme = request.url?.scheme?.lowercase()
              if (scheme == "mailto" || scheme == "tel" || scheme == "sms") {
                return runCatching {
                  startActivity(Intent(Intent.ACTION_VIEW, request.url))
                  true
                }.getOrDefault(true)
              }
              if (OffDeviceRequests.openWithConsent(this@HelpActivity, url)) {
                return true
              }
              return false
            }

            override fun onPageFinished(
              view: WebView?,
              url: String?,
            ) {
              super.onPageFinished(view, url)
              val elapsed = SystemClock.elapsedRealtime() - loadStartedAt
              log.info(
                "Loaded '{}' in {} ms; in-process totals: {}",
                url,
                elapsed,
                DocumentationRequestInterceptor.shared()?.servedSummary() ?: "n/a",
              )
            }
          }
      }
    webView = web
    page.panel.isVisible = false
    page.root.addView(web)
    documentBack.isEnabled = true
    // 加载前把 WebView 留在设备内：关 Safe Browsing、接管 ServiceWorker、就位代理拦截。
    OffDeviceRequests.keepOnDevice(web.settings) {
      if (webView !== web) return@keepOnDevice
      web.loadUrl(url)
    }
  }

  private fun closeDocument() {
    val web = webView ?: return
    webView = null
    page.root.removeView(web)
    web.destroy()
  }

  override fun onDestroy() {
    closeDocument()
    super.onDestroy()
  }
}
