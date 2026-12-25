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

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import com.tom.rv2ide.documentation.utils.ContentTypeHeaders
import com.tom.rv2ide.documentation.utils.RangeResponse
import com.tom.rv2ide.utils.Environment
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicLong
import org.slf4j.LoggerFactory

/**
 * Answers documentation requests from `documentation.db` in-process, so a WebView never opens a
 * socket to `WebServer` for them.
 *
 * <p>Ported from CodeOnTheGo `documentation/DocumentationRequestInterceptor.kt` (GPL-3.0).
 *
 * Wire it into a WebView through `WebViewClient.shouldInterceptRequest`. The URLs do not change:
 * this matches the same `http://localhost:6174/...` space the server listens on. Anything this
 * returns null for -- a `/pr/` developer endpoint, an unknown path, a read that fails, or the
 * `AndroidCodeStudio.nointercept` sentinel -- falls through to that server unchanged.
 */
class DocumentationRequestInterceptor(
    private val contentSource: DocumentationContentSource,
) {
  private val log = LoggerFactory.getLogger(DocumentationRequestInterceptor::class.java)

  // Measurement switch: creating the sentinel puts documentation back on the local web server,
  // so one build can compare both transports. Read once, like the server's other file flags.
  private val disabled = DocDbDebugFlags.noInterceptEnabled()

  private val servedRequests = AtomicLong()
  private val servedBytes = AtomicLong()

  /**
   * Serves a documentation request from the in-process content source.
   *
   * @return The WebView response, or `null` to allow the request to fall back to the web server.
   */
  fun intercept(request: WebResourceRequest?): WebResourceResponse? {
    if (request == null) return null
    return try {
      replyFor(request)?.let { (content, reply) -> response(content, reply) }
    } catch (e: Throwable) {
      // Throwable, not Exception: this runs on a Chromium thread, where an escaping Error takes
      // the process down. The contract is that anything returning null falls through to the
      // local web server.
      log.error(
          "Serving {} in-process failed; falling back to the web server",
          request.url,
          e,
      )
      null
    }
  }

  /**
   * Resolves documentation content for a request eligible for in-process serving.
   *
   * @return The matching documentation content, or `null` when the request is unsupported or no
   *   content is found.
   */
  internal fun contentFor(request: WebResourceRequest): DocumentationContent? {
    if (disabled) return null
    if (!request.method.equals("GET", ignoreCase = true)) return null

    val url = request.url ?: return null
    if (!isLocalDocHost(url)) return null

    // encodedPath, not path: stored Content.path rows are percent-encoded, so the raw target is
    // what matches them. The source falls back to the decoded form on a miss, identically for
    // both transports (see DocumentationContentSource.lookupRequestPath).
    val path = url.encodedPath?.removePrefix("/").orEmpty()
    if (path.isEmpty() || path.startsWith("pr/")) return null

    return when (val lookup = contentSource.lookupRequestPath(path).lookup) {
      is DocumentationLookup.Found -> lookup.content
      else -> null
    }
  }

  /**
   * The content for [request] and how to answer its `Range`, counted in [servedSummary] by what
   * the WebView sends: for a 206 that is the range, not the whole row, and a request the WebView
   * fails is not counted at all.
   */
  internal fun replyFor(request: WebResourceRequest): Pair<DocumentationContent, RangeResponse>? {
    val content = contentFor(request) ?: return null
    val range = rangeHeader(request.requestHeaders)
    val reply = RangeResponse.of(range, content.bytes.size)

    if (reply.rejected) {
      log.debug(
          "Range '{}' for '{}' is one the WebView fails; not counted as served.",
          range,
          request.url?.encodedPath,
      )
      return content to reply
    }

    servedRequests.incrementAndGet()
    servedBytes.addAndGet(reply.sentLength.toLong())
    if (log.isDebugEnabled) {
      log.debug(
          "Served '{}' in-process, {} of {} bytes.",
          request.url?.encodedPath,
          reply.sentLength,
          content.bytes.size,
      )
      if (range != null) {
        log.debug(
            "Answered Range '{}' with {} {}.",
            range,
            reply.status,
            reply.headers["Content-Range"].orEmpty(),
        )
      }
    }

    return content to reply
  }

  /** What this instance has answered without a socket. */
  fun servedSummary(): String =
      if (disabled) {
        "in-process serving is off (${DocDbDebugFlags.NO_INTERCEPT_FLAG} exists)"
      } else {
        "${servedRequests.get()} requests, ${servedBytes.get()} bytes served in-process"
      }

  /** Drops this interceptor's compiled templates; the source recompiles them on demand. */
  fun clearTemplateCache() = contentSource.clearTemplateCache()

  /** Reopens the database immediately after a content package replaces it on disk. */
  fun reload() = contentSource.reload()

  private fun response(
      content: DocumentationContent,
      reply: RangeResponse,
  ): WebResourceResponse {
    val (type, charset) = mimeAndCharset(content.mimeType)
    return WebResourceResponse(
        type,
        charset,
        reply.status,
        reply.reason,
        reply.headers,
        ByteArrayInputStream(content.bytes, 0, reply.streamLength),
    )
  }

  private fun isLocalDocHost(uri: Uri): Boolean {
    val host = uri.host ?: return false
    if (host != SERVER_HOST && host != "127.0.0.1") return false
    return uri.port == SERVER_PORT
  }

  companion object {
    const val PORT = 6174
    const val INDEX_URL = "http://localhost:$PORT/i/index.html"
    private const val SERVER_HOST = "localhost"
    private const val SERVER_PORT = PORT

    private val log = LoggerFactory.getLogger(DocumentationRequestInterceptor::class.java)

    /** A request's `Range` value, looked up regardless of case, as header names are. */
    internal fun rangeHeader(headers: Map<String, String>?): String? =
        headers?.entries?.firstOrNull { it.key.equals("Range", ignoreCase = true) }?.value

    /** Separates a MIME type from its optional charset (shared with the WebServer). */
    internal fun mimeAndCharset(mimeType: String): Pair<String, String?> =
        ContentTypeHeaders.typeAndCharset(mimeType)

    // Not `lazy`: it memoizes whatever the initializer returned, including null, and null here is
    // a transient state rather than a verdict. Only a successful construction is cached; a null
    // is retried on the next request.
    @Volatile private var sharedInstance: DocumentationRequestInterceptor? = null

    /**
     * The interceptor every WebView in the process shares, and with it one database handle.
     * Deliberately separate from the source `WebServer` builds from its own config: the server's
     * comes and goes with the activity that starts it, a WebView can outlive that, and neither
     * should be able to close the other's handle.
     *
     * Null while `Environment.DOC_DB` is unset or cannot be opened; the caller retries later.
     */
    @JvmStatic
    fun shared(): DocumentationRequestInterceptor? {
      sharedInstance?.let { return it }
      val db = Environment.DOC_DB ?: return null
      if (!db.isFile) return null
      synchronized(this) {
        sharedInstance?.let { return it }
        val source =
            runCatching {
                  DocumentationContentSource(db, DocDbDebugFlags.debugDatabaseFile()).also {
                    it.open()
                  }
                }
                .getOrNull() ?: return null
        return DocumentationRequestInterceptor(source).also { sharedInstance = it }
      }
    }

    @JvmStatic
    fun isSharedInitialized(): Boolean = sharedInstance != null

    /**
     * Clears `shared`'s compiled templates, for the developer clear-cache sentinel. A no-op when
     * `shared` has never been touched: it is not created just to empty a cache that does not exist
     * yet.
     */
    @JvmStatic
    fun clearSharedTemplateCache() {
      // sharedInstance, not shared: asking must not construct the interceptor as a side effect.
      sharedInstance?.clearTemplateCache()
    }

    @JvmStatic
    fun resetForTest() {
      sharedInstance?.contentSource?.close()
      sharedInstance = null
    }
  }
}
