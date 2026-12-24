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

package com.tom.rv2ide.idetooltips

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.text.Html
import android.view.Gravity
import android.view.InputDevice
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageButton
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.tom.rv2ide.documentation.DocDbDebugFlags
import com.tom.rv2ide.documentation.OffDeviceRequests
import com.tom.rv2ide.utils.Environment
import com.tom.rv2ide.utils.isSystemInDarkMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.File
import com.tom.rv2ide.resources.R as ResR

/**
 * Host callbacks the app registers so the tooltip popup can navigate without this module depending
 * on the app (module dependencies point app -> libraries, never the reverse).
 */
interface TooltipHost {
  /** Opens an in-app documentation URL (`http://localhost:6174/...`) in the help viewer. */
  fun openHelp(
    context: Context,
    url: String,
    title: String,
  )

  /** Opens an off-device link after asking for consent; needs the current Activity. */
  fun openExternal(
    activity: Activity,
    url: String,
  )
}

/**
 * Tooltip 数据读取与弹窗入口（04 Phase 3）。
 *
 * <p>Ported from CodeOnTheGo `idetooltips/ToolTipManager.kt` (GPL-3.0)。数据层每次调用时解析
 * 数据库路径（修正 CoGo 在对象静态初始化时读 `Environment.DOC_DB` 的问题）；弹窗 UI 直接
 * 移植其 Tier 1 summary → See more → Tier 2 detail + Tier 3 链接，以及长按帮助辅助
 * （见 `ViewUtils.kt`）。
 *
 * <p>阻塞 I/O（查询数据库）在 IO 线程执行；弹窗操作在主线程。
 */
object ToolTipManager {
  private val log = LoggerFactory.getLogger(ToolTipManager::class.java)
  private const val DEFAULT_HOVER_DISMISS_DELAY_MS = 800L

  /**
   * 由 app 在启动时注入的帮助/外链导航回调。未注入时内部链接只记日志，外链退化为
   * [OffDeviceRequests.openWithConsent]。
   */
  @JvmStatic @Volatile
  var host: TooltipHost? = null

  private var activePopupWindow: PopupWindow? = null
  private val dismissHandler = Handler(Looper.getMainLooper())
  private var pendingDismiss: Runnable? = null

  /**
   * 查询一条 tooltip；不存在/读失败返回 null（不抛）。
   *
   * @param context 未使用，保留与 CoGo 签名兼容
   */
  @JvmStatic
  @Suppress("UNUSED_PARAMETER")
  fun getTooltip(
    context: Context?,
    category: String,
    tag: String,
  ): IDETooltipItem? = getTooltip(resolveActiveDatabase(), category, tag)

  /** 从指定数据库文件查询 tooltip；不存在/读失败返回 null。 */
  @JvmStatic
  fun getTooltip(
    databaseFile: File?,
    category: String,
    tag: String,
  ): IDETooltipItem? {
    val file = databaseFile?.takeIf { it.isFile } ?: return null
    return try {
      SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { database ->
        try {
          TooltipQuery.queryTooltip(database, category, tag)
        } catch (e: NoTooltipFoundException) {
          log.debug("No tooltip for category '{}' tag '{}'", category, tag)
          null
        } catch (e: Exception) {
          log.warn("Failed to read tooltip for category '{}' tag '{}'", category, tag, e)
          null
        }
      }
    } catch (e: Exception) {
      log.warn("Failed to open documentation database '{}'", file.absolutePath, e)
      null
    }
  }

  /**
   * 当前生效的数据库文件：debug 构建下 `/sdcard/Download/documentation.db` 比安装库新
   * （mtime 更大或大小不同）时用调试库，否则用安装库 [Environment.DOC_DB]。
   */
  @JvmStatic
  fun resolveActiveDatabase(): File? {
    val installed = Environment.DOC_DB
    val debug = DocDbDebugFlags.debugDatabaseFile()
    if (debug != null && debug.isFile) {
      val installedTimestamp = if (installed != null && installed.isFile) installed.lastModified() else -1L
      val installedSize = if (installed != null && installed.isFile) installed.length() else -1L
      if (debug.lastModified() > installedTimestamp || debug.length() != installedSize) {
        return debug
      }
    }
    return installed?.takeIf { it.isFile }
  }

  /** 当前是否有可能展示弹窗：Activity 未销毁且 anchor 仍挂在窗口上。 */
  @JvmStatic
  fun canShowPopup(
    context: Context,
    view: View,
  ): Boolean {
    val activity = context.findActivity()
    val isLifecycleValid =
      if (activity != null) {
        !activity.isFinishing && !activity.isDestroyed
      } else {
        true
      }
    val viewAttached = view.isAttachedToWindow && view.windowToken != null
    return isLifecycleValid && viewAttached
  }

  /** 关闭当前 tooltip 弹窗并取消挂起的延迟关闭。 */
  @JvmStatic
  fun dismissActiveTooltip() {
    cancelScheduledDismiss()
    activePopupWindow?.dismiss()
    activePopupWindow = null
  }

  /** 鼠标悬停离开弹窗后延迟关闭，悬停回来时取消。 */
  @JvmStatic
  @JvmOverloads
  fun scheduleActiveTooltipDismiss(delayMs: Long = DEFAULT_HOVER_DISMISS_DELAY_MS) {
    cancelScheduledDismiss()
    val popup = activePopupWindow ?: return
    pendingDismiss =
      Runnable {
        if (activePopupWindow === popup) {
          popup.dismiss()
        }
      }.also { dismissHandler.postDelayed(it, delayMs) }
  }

  @JvmStatic
  fun cancelScheduledDismiss() {
    pendingDismiss?.let { dismissHandler.removeCallbacks(it) }
    pendingDismiss = null
  }

  /** 显示 IDE 分类（[TooltipCategory.IDE]）的 tooltip。 */
  @JvmStatic
  @JvmOverloads
  fun showIdeCategoryTooltip(
    context: Context,
    anchorView: View,
    tag: String,
    requestFocus: Boolean = true,
  ) {
    showTooltip(
      context = context,
      anchorView = anchorView,
      category = TooltipCategory.IDE,
      tag = tag,
      requestFocus = requestFocus,
    )
  }

  /**
   * 异步查询并显示 `(category, tag)` 的 tooltip。没有内容时仍显示「暂无提示」回退弹窗，
   * 与 CoGo 行为一致。
   */
  @JvmStatic
  @JvmOverloads
  fun showTooltip(
    context: Context,
    anchorView: View,
    category: String,
    tag: String,
    requestFocus: Boolean = true,
  ) {
    CoroutineScope(Dispatchers.Main).launch {
      val tooltipItem = withContext(Dispatchers.IO) { getTooltip(context, category, tag) }
      if (tooltipItem != null) {
        showTooltipPopupSafely(context, anchorView, 0, tooltipItem, requestFocus)
      } else {
        log.debug("No tooltip for category='{}', tag='{}'; showing documentation fallback", category, tag)
        showTooltipPopupSafely(
          context = context,
          anchorView = anchorView,
          level = 0,
          tooltipItem = IDETooltipItem(-1, -1, category, tag, "", "", arrayListOf(), ""),
          requestFocus = requestFocus,
        )
      }
    }
  }

  /**
   * 有 tooltip 时显示弹窗，否则调用 [onMissing]（例如工具栏动作保留自己的帮助浮层）。
   */
  @JvmStatic
  @JvmOverloads
  fun showTooltipOrElse(
    context: Context,
    anchorView: View,
    category: String,
    tag: String,
    requestFocus: Boolean = true,
    onMissing: () -> Unit,
  ) {
    CoroutineScope(Dispatchers.Main).launch {
      val tooltipItem = withContext(Dispatchers.IO) { getTooltip(context, category, tag) }
      if (tooltipItem != null) {
        showTooltipPopupSafely(context, anchorView, 0, tooltipItem, requestFocus)
      } else {
        onMissing()
      }
    }
  }

  private fun showTooltipPopupSafely(
    context: Context,
    anchorView: View,
    level: Int,
    tooltipItem: IDETooltipItem,
    requestFocus: Boolean,
  ) {
    try {
      showTooltipPopup(context, anchorView, level, tooltipItem, requestFocus)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Throwable) {
      log.error("Failed to show tooltip for category='{}' tag='{}'", tooltipItem.category, tooltipItem.tag, e)
    }
  }

  private fun showTooltipPopup(
    context: Context,
    anchorView: View,
    level: Int,
    tooltipItem: IDETooltipItem,
    requestFocus: Boolean,
  ) {
    setupAndShowTooltipPopup(
      context = context,
      anchorView = anchorView,
      level = level,
      tooltipItem = tooltipItem,
      requestFocus = requestFocus,
      onActionButtonClick = { popupWindow, urlContent ->
        popupWindow.dismiss()
        val currentHost = host
        if (currentHost != null) {
          currentHost.openHelp(context, urlContent.first, urlContent.second)
        } else {
          log.warn("No tooltip host registered; cannot open help link '{}'", urlContent.first)
        }
      },
      onSeeMoreClicked = { popupWindow, nextLevel, item ->
        popupWindow.dismiss()
        showTooltipPopup(context, anchorView, nextLevel, item, requestFocus)
      },
    )
  }

  @SuppressLint("SetJavaScriptEnabled")
  private fun setupAndShowTooltipPopup(
    context: Context,
    anchorView: View,
    level: Int,
    tooltipItem: IDETooltipItem,
    requestFocus: Boolean,
    onActionButtonClick: (popupWindow: PopupWindow, url: Pair<String, String>) -> Unit,
    onSeeMoreClicked: (popupWindow: PopupWindow, nextLevel: Int, tooltipItem: IDETooltipItem) -> Unit,
  ) {
    if (!canShowPopup(context, anchorView)) {
      log.warn("Cannot show tooltip: activity destroyed or view detached")
      return
    }

    val inflater = LayoutInflater.from(context)
    val popupView = inflater.inflate(R.layout.ide_tooltip_window, null)
    val displayMetrics = anchorView.resources.displayMetrics
    val popupWidth =
      minOf(displayMetrics.widthPixels - dp(context, 24) * 2, dp(context, 340)).coerceAtLeast(dp(context, 220))
    val popupWindow = PopupWindow(popupView, popupWidth, ViewGroup.LayoutParams.WRAP_CONTENT)

    val seeMore = popupView.findViewById<TextView>(R.id.see_more)
    val webView = popupView.findViewById<WebView>(R.id.webview)
    val infoButton = popupView.findViewById<ImageButton>(R.id.icon_info)

    val isDarkMode = context.isSystemInDarkMode()
    val bodyColorHex =
      ContextCompat
        .getColor(
          context,
          if (isDarkMode) ResR.color.tooltip_text_color_dark else ResR.color.tooltip_text_color_light,
        ).toCssHex()
    val linkColorHex =
      ContextCompat
        .getColor(
          context,
          if (isDarkMode) ResR.color.tooltip_link_color_dark else ResR.color.tooltip_link_color_light,
        ).toCssHex()

    val detailContent = tooltipItem.detail.takeUnless { it.isMissingTooltipContent() } ?: ""
    val tooltipHtmlContent =
      when (level) {
        0 -> {
          tooltipItem.summary.takeUnless { it.isMissingTooltipContent() }
            ?: context.getString(
              ResR.string.tooltip_missing_fallback_html,
              context.getString(ResR.string.docs_url),
            )
        }

        1 -> {
          if (tooltipItem.buttons.isNotEmpty()) {
            val buttonsSeparator = context.getString(ResR.string.tooltip_buttons_separator)
            val linksHtml =
              tooltipItem.buttons.joinToString(buttonsSeparator) { (label, url) ->
                context.getString(ResR.string.tooltip_links_html_template, url, linkColorHex, label)
              }
            if (detailContent.isNotBlank()) {
              context.getString(ResR.string.tooltip_detail_links_template, detailContent, linksHtml)
            } else {
              linksHtml
            }
          } else {
            detailContent
          }
        }

        else -> {
          ""
        }
      }

    val styledHtml =
      context.getString(ResR.string.tooltip_html_template, bodyColorHex, tooltipHtmlContent, linkColorHex)

    webView.webViewClient =
      object : WebViewClient() {
        override fun shouldInterceptRequest(
          view: WebView,
          request: WebResourceRequest,
        ): WebResourceResponse? = OffDeviceRequests.block(request) ?: super.shouldInterceptRequest(view, request)

        override fun shouldOverrideUrlLoading(
          view: WebView?,
          request: WebResourceRequest?,
        ): Boolean {
          val clickedUrl = request?.url?.toString() ?: return true
          if (OffDeviceRequests.isOffDevice(clickedUrl) || !isLocalDocUrl(clickedUrl)) {
            val activity = OffDeviceRequests.activityFor(context, anchorView.context)
            if (activity == null) {
              Toast.makeText(context, ResR.string.tooltip_link_cannot_open, Toast.LENGTH_LONG).show()
            } else {
              popupWindow.dismiss()
              val currentHost = host
              if (currentHost != null) {
                currentHost.openExternal(activity, clickedUrl)
              } else {
                OffDeviceRequests.openWithConsent(activity, clickedUrl)
              }
            }
            return true
          }
          popupWindow.dismiss()
          val buttonLabel = tooltipItem.buttons.find { it.second == clickedUrl }?.first ?: tooltipItem.tag
          onActionButtonClick(popupWindow, Pair(clickedUrl, buttonLabel))
          return true
        }
      }

    webView.settings.javaScriptEnabled = true
    webView.setBackgroundColor(Color.TRANSPARENT)
    OffDeviceRequests.keepOnDevice(webView.settings) {
      webView.loadDataWithBaseURL(null, styledHtml, "text/html", "UTF-8", null)
    }

    seeMore.setOnClickListener {
      popupWindow.dismiss()
      val nextLevel = if (level == 0) 1 else level + 1
      onSeeMoreClicked(popupWindow, nextLevel, tooltipItem)
    }
    val shouldShowSeeMore = level == 0 && (detailContent.isNotBlank() || tooltipItem.buttons.isNotEmpty())
    seeMore.visibility = if (shouldShowSeeMore) View.VISIBLE else View.GONE
    seeMore.setTextColor(
      ContextCompat.getColor(
        context,
        if (isDarkMode) ResR.color.tooltip_link_color_dark else ResR.color.tooltip_link_color_light,
      ),
    )

    popupWindow.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    popupView.setBackgroundResource(R.drawable.idetooltip_popup_background)

    dismissActiveTooltip()
    activePopupWindow = popupWindow
    popupWindow.setOnDismissListener {
      cancelScheduledDismiss()
      if (activePopupWindow === popupWindow) {
        activePopupWindow = null
      }
    }

    popupWindow.isFocusable = requestFocus
    popupWindow.isOutsideTouchable = true
    popupWindow.showAtLocation(anchorView, Gravity.CENTER, 0, 0)

    val iconTintColor =
      ContextCompat.getColor(
        context,
        if (isDarkMode) ResR.color.tooltip_text_color_dark else ResR.color.tooltip_text_color_light,
      )
    infoButton.setColorFilter(iconTintColor)
    infoButton.setOnClickListener { onInfoButtonClicked(context, popupWindow, tooltipItem) }

    val hoverGuard: (MotionEvent) -> Unit = label@{ event ->
      if (!event.isFromSource(InputDevice.SOURCE_MOUSE)) return@label
      when (event.actionMasked) {
        MotionEvent.ACTION_HOVER_ENTER,
        MotionEvent.ACTION_HOVER_MOVE,
        -> cancelScheduledDismiss()

        MotionEvent.ACTION_HOVER_EXIT -> scheduleActiveTooltipDismiss()
      }
    }
    val hoverListener =
      View.OnHoverListener { _, event ->
        hoverGuard(event)
        false
      }
    popupView.setOnHoverListener(hoverListener)
    webView.setOnHoverListener(hoverListener)
    seeMore.setOnHoverListener(hoverListener)
    infoButton.setOnHoverListener(hoverListener)
    cancelScheduledDismiss()
  }

  /** 点击 info 图标显示该条 tooltip 的调试元数据。 */
  private fun onInfoButtonClicked(
    context: Context,
    popupWindow: PopupWindow,
    tooltip: IDETooltipItem,
  ) {
    popupWindow.dismiss()
    val buttonsFormatted =
      tooltip.buttons.joinToString {
        context.getString(ResR.string.tooltip_debug_button_item_template, it.first, it.second)
      }
    val metadata =
      context.getString(
        ResR.string.tooltip_debug_metadata_html,
        tooltip.lastChange,
        tooltip.rowId,
        tooltip.id,
        tooltip.category,
        tooltip.tag,
        Html.escapeHtml(tooltip.summary),
        Html.escapeHtml(tooltip.detail),
        buttonsFormatted,
      )
    AlertDialog
      .Builder(context)
      .setTitle(context.getString(ResR.string.tooltip_debug_dialog_title))
      .setMessage(Html.fromHtml(metadata, Html.FROM_HTML_MODE_LEGACY))
      .setPositiveButton(android.R.string.ok) { dialog, _ -> dialog.dismiss() }
      .setCancelable(true)
      .show()
  }

  private fun isLocalDocUrl(url: String): Boolean = url.startsWith("http://localhost:6174/") || url.startsWith("http://127.0.0.1:6174/")

  private fun String.isMissingTooltipContent(): Boolean = isBlank() || trim().equals("n/a", ignoreCase = true)

  private fun Int.toCssHex(): String = String.format("#%06X", 0xFFFFFF and this)

  private fun dp(
    context: Context,
    value: Int,
  ): Int = (value * context.resources.displayMetrics.density).toInt()

  private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
      if (current is Activity) return current
      current = current.baseContext
    }
    return null
  }
}
