package com.example.markdownrender

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.fragment.app.Fragment

/**
 * 插件全屏页面：用只读 WebView（不启用 JavaScript）显示 [MarkdownRenderer] 生成的 HTML。
 *
 * <p>要预览的文件由 [MarkdownRenderPlugin.handleFileOpen] 在启动宿主页面前写入
 * [MarkdownRenderPlugin.pendingFile]；宿主 `PluginScreenActivity` 随后用插件 ClassLoader
 * 实例化本 Fragment。文件缺失（例如进程重建后）时显示占位说明而不是崩溃。
 */
class MarkdownRenderFragment : Fragment() {

  private var webView: WebView? = null

  @SuppressLint("SetJavaScriptEnabled")
  override fun onCreateView(
      inflater: LayoutInflater,
      container: ViewGroup?,
      savedInstanceState: Bundle?,
  ): View {
    val context = requireContext()
    val dark =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    val file = MarkdownRenderPlugin.pendingFile
    val title = file?.name ?: "Markdown"
    val markdown =
        file?.let { candidate ->
          runCatching { if (candidate.isFile) candidate.readText() else null }.getOrNull()
        }
    val html =
        if (markdown != null) {
          MarkdownRenderer.render(markdown, title, dark)
        } else {
          val message =
              localized(
                  "文件不存在或无法读取：$title",
                  "The file is missing or could not be read: $title",
              )
          MarkdownRenderer.renderMessage(message, title, dark)
        }

    val web =
        WebView(context).apply {
          setBackgroundColor(if (dark) 0xFF1E1B19.toInt() else 0xFFFFFDF8.toInt())
          settings.javaScriptEnabled = false
          settings.domStorageEnabled = false
          settings.allowFileAccess = false
          settings.allowContentAccess = false
          settings.setSupportZoom(true)
          settings.builtInZoomControls = true
          settings.displayZoomControls = false
          webViewClient =
              object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest,
                ): Boolean {
                  val uri = request.url
                  if (uri.scheme == "http" || uri.scheme == "https" || uri.scheme == "mailto") {
                    try {
                      startActivity(Intent(Intent.ACTION_VIEW, uri))
                    } catch (_: ActivityNotFoundException) {
                      // 没有浏览器时保持当前页面，不导航
                    } catch (_: SecurityException) {
                      // 同上
                    }
                  }
                  return true
                }
              }
          loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
        }
    webView = web
    return web
  }

  override fun onDestroyView() {
    webView?.let { web ->
      web.stopLoading()
      web.destroy()
    }
    webView = null
    super.onDestroyView()
  }

  private fun localized(zh: String, en: String): String =
      if (resources.configuration.locales[0].language.startsWith("zh")) zh else en
}
