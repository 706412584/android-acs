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

package com.tom.rv2ide.documentation

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import com.tom.rv2ide.app.BaseApplication
import java.io.ByteArrayInputStream
import java.net.URI
import java.net.URISyntaxException
import org.slf4j.LoggerFactory

/**
 * Keeps the documentation WebViews on the device.
 *
 * <p>Ported from CodeOnTheGo `documentation/OffDeviceRequests.kt` (GPL-3.0). Documentation pages
 * may reference remote resources, and a WebView fetches anything its client does not answer. So
 * each documentation WebView answers off-device requests with [block], sends tapped off-device
 * links through [openWithConsent], and calls [keepOnDevice] before loading anything.
 *
 * [block] sees only what reaches `shouldInterceptRequest`. A page can still reach the network
 * without it: `<link rel=preconnect>` and `dns-prefetch`, WebSockets, WebRTC, and each hop of a
 * redirect. The upstream implementation also overrides the WebView proxy through
 * `androidx.webkit`; ACS does not bundle `androidx.webkit` yet, so [blockHosts] logs that
 * limitation and degrades to the interceptor-only protection (the documented fallback in
 * 04 专题 §5 Phase 2).
 *
 * Not `WebSettings.blockNetworkLoads`: that would also stop requests to the local web server on
 * localhost:6174, which the `/pr/` endpoints and the `AndroidCodeStudio.nointercept` fallback
 * rely on.
 */
object OffDeviceRequests {
  private val log = LoggerFactory.getLogger(OffDeviceRequests::class.java)

  private val LOOPBACK_V4 = Regex("""127\.\d{1,3}\.\d{1,3}\.\d{1,3}""")

  private const val AUTOFILL_SERVER = "content-autofill.googleapis.com"

  private var offline = true

  // Chromium ends an http(s) authority at / \ ? or #, so http://evil.com\@localhost/ is evil.com.
  private val AUTHORITY = Regex("""^([A-Za-z][A-Za-z0-9+.-]*)://([^/\\?#]*)""")

  /**
   * Whether [url] is an http(s) URL whose host is not this device. Fails closed: an http(s) URL
   * that cannot be parsed, or has no host, counts as off-device. Other schemes (data:, file:,
   * about:, blob:) never leave the device.
   */
  @JvmStatic
  fun isOffDevice(url: String): Boolean = offDeviceHost(url) != null

  /**
   * An empty local response for an off-device request.
   *
   * @return The response, or `null` for a request that stays on the device, so the caller goes on
   *   as before: to the documentation interceptor, then the local web server.
   */
  @JvmStatic
  fun block(request: WebResourceRequest?): WebResourceResponse? {
    val host = offDeviceHost(request?.url?.toString() ?: return null) ?: return null
    log.info("Blocked an off-device request to {}", host)
    return WebResourceResponse(
        "text/plain",
        "utf-8",
        204,
        "No Content",
        emptyMap(),
        ByteArrayInputStream(ByteArray(0)),
    )
  }

  /**
   * Sends an off-device [url] through a consent dialog, which opens it outside the app.
   *
   * @return `true` if [url] was off-device and so handled here.
   */
  @JvmStatic
  fun openWithConsent(
      activity: Activity,
      url: String,
  ): Boolean {
    if (!isOffDevice(url)) return false
    val host = runCatching { Uri.parse(url).host }.getOrNull() ?: url
    AlertDialog.Builder(activity)
        .setTitle("打开外部链接")
        .setMessage("将在浏览器中打开外部链接：\n$host\n\n$url")
        .setPositiveButton("打开") { _, _ -> openExternally(activity, url) }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
    return true
  }

  private fun openExternally(activity: Activity, url: String) {
    val app = activity.application
    if (app is BaseApplication) {
      app.openUrl(url)
      return
    }
    runCatching {
      activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
  }

  /**
   * The first of [contexts] that is, or wraps, an [Activity], for [openWithConsent], which needs
   * one to ask.
   */
  @JvmStatic
  fun activityFor(vararg contexts: Context?): Activity? =
      contexts.firstNotNullOfOrNull { it?.findActivity() }

  /**
   * Closes ways a WebView reaches the network that [block] does not see. Call it before the
   * WebView loads anything.
   *
   * [load] runs, on the main thread, once the proxy block is in place; start the first page there.
   */
  @JvmStatic
  fun keepOnDevice(
      settings: WebSettings,
      load: () -> Unit,
  ) {
    settings.safeBrowsingEnabled = false
    ServiceWorkerController.getInstance().setServiceWorkerClient(serviceWorkerClient)
    blockHosts(load)
  }

  /**
   * Sets which hosts no WebView in the app may reach: every one when [offline], otherwise only
   * [AUTOFILL_SERVER]. Until this is called the app counts as offline.
   */
  @JvmStatic
  fun setOffline(offline: Boolean) {
    this.offline = offline
    runCatching { blockHosts {} }
        .onFailure { log.error("Could not set which hosts WebViews may reach", it) }
  }

  /**
   * Upstream points the blocked hosts at a dead local proxy through `androidx.webkit`
   * `ProxyController`. ACS does not bundle `androidx.webkit`, so this logs the degradation and
   * runs [whenBlocked] right away: `shouldInterceptRequest` still blocks every off-device request
   * it sees, but preconnect/dns-prefetch/WebSocket requests are not covered.
   */
  private fun blockHosts(whenBlocked: () -> Unit) {
    log.warn(
        "This build cannot override the WebView proxy (androidx.webkit is not bundled); " +
            "preconnect, dns-prefetch and WebSocket requests may leave the device " +
            "(offline={}, autofill={})",
        offline,
        AUTOFILL_SERVER,
    )
    whenBlocked()
  }

  private val serviceWorkerClient =
      object : ServiceWorkerClient() {
        override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? =
            block(request)
      }

  // The host [url] would connect to (the URL itself when it has no host to read), or null if it
  // stays on the device. The URLs a WebView hands its client are already canonical (lowercase
  // host, no backslashes), so where java.net.URI parses one it finds the same host, userinfo
  // included: http://localhost@example.com is example.com. Leading and trailing spaces and control
  // characters, and tabs and line breaks anywhere, are dropped first, as the URL Standard has
  // Chromium drop them: "http\n://evil.com/" loads evil.com.
  private fun offDeviceHost(rawUrl: String): String? {
    val url =
        rawUrl.trim { it <= ' ' }.filterNot { it == '\t' || it == '\n' || it == '\r' }
    val uri =
        try {
          URI(url)
        } catch (e: URISyntaxException) {
          return offDeviceHostOfUnparsed(url)
        }
    val scheme = uri.scheme?.lowercase()
    if (scheme != "http" && scheme != "https") return null
    val host = uri.host?.lowercase()?.removeSurrounding("[", "]") ?: return url
    return if (isThisDevice(host)) null else host
  }

  // java.net.URI rejects some characters a canonical URL keeps (a | in a query, a stray % in a
  // path), so read only scheme://authority. A URL even that cannot read stays off-device.
  private fun offDeviceHostOfUnparsed(url: String): String? {
    val match = AUTHORITY.find(url)
    if (match == null) {
      return if (url.startsWith("http:", ignoreCase = true) ||
          url.startsWith("https:", ignoreCase = true)) {
        url
      } else {
        null
      }
    }
    val scheme = match.groupValues[1].lowercase()
    if (scheme != "http" && scheme != "https") return null
    val authority = match.groupValues[2].substringAfterLast('@')
    val host =
        if (authority.startsWith("[")) {
          authority.substringBefore(']').removePrefix("[")
        } else {
          authority.substringBefore(':')
        }.lowercase()
    return if (isThisDevice(host)) null else host.ifEmpty { url }
  }

  private fun isThisDevice(host: String): Boolean =
      host == "localhost" || host == "::1" || LOOPBACK_V4.matches(host)

  private fun Context.findActivity(): Activity? {
    var context: Context? = this
    while (context is ContextWrapper) {
      if (context is Activity) return context
      context = context.baseContext
    }
    return null
  }
}
