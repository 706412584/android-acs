/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidCodeStudio is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.ubuntu

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.text.TextUtils
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import com.tom.rv2ide.R

/** 全屏 WebView 预览 Ubuntu 本地服务（`http://127.0.0.1:<port>/`）。 */
class LocalWebPreviewActivity : Activity() {

  private var webView: WebView? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val port = intent.getIntExtra(LocalPreview.EXTRA_PORT, 0)
    val url =
        intent.getStringExtra(LocalPreview.EXTRA_URL)
            ?: runCatching { LocalPreview.previewUrl(port) }.getOrNull()
    if (url == null) {
      finish()
      return
    }
    setTitle(R.string.ubuntu_preview_title)
    val web = WebView(this)
    configureWebView(web)
    setContentView(web)
    webView = web
    web.loadUrl(url)
  }

  @SuppressLint("SetJavaScriptEnabled")
  private fun configureWebView(web: WebView) {
    val settings = web.settings
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    settings.useWideViewPort = true
    settings.loadWithOverviewMode = true
    CookieManager.getInstance().setAcceptCookie(true)
    CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)

    web.webViewClient =
        object : WebViewClient() {
          override fun shouldOverrideUrlLoading(
              view: WebView,
              request: WebResourceRequest,
          ): Boolean {
            val scheme = request.url?.scheme
            return scheme != null &&
                !scheme.equals("http", ignoreCase = true) &&
                !scheme.equals("https", ignoreCase = true)
          }

          override fun onReceivedError(
              view: WebView,
              request: WebResourceRequest,
              error: WebResourceError,
          ) {
            super.onReceivedError(view, request, error)
            if (request.isForMainFrame) {
              val title = TextUtils.htmlEncode(getString(R.string.ubuntu_preview_error))
              val desc = TextUtils.htmlEncode(error.description?.toString() ?: "")
              val page = TextUtils.htmlEncode(view.url ?: "")
              val html =
                  "<html><body style=\"font-family:sans-serif;padding:24px\">" +
                      "<h3>$title</h3><p>$desc</p><p>$page</p></body></html>"
              view.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
            }
          }
        }
    web.webChromeClient = object : WebChromeClient() {}
  }

  @Suppress("DEPRECATION")
  override fun onBackPressed() {
    val web = webView
    if (web != null && web.canGoBack()) {
      web.goBack()
    } else {
      super.onBackPressed()
    }
  }

  override fun onDestroy() {
    val web = webView
    webView = null
    if (web != null) {
      web.loadUrl("about:blank")
      web.destroy()
    }
    super.onDestroy()
  }
}
