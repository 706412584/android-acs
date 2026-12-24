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

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup

/**
 * 显示 [tag]（[category] 下）的 tooltip，锚定到 [anchor]；tag 为空时不做任何事。
 *
 * <p>Ported from CodeOnTheGo `idetooltips/utils/ViewUtils.kt` (GPL-3.0)。
 *
 * [playHapticFeedback] 默认为 `true`，用于 [android.view.GestureDetector] 这类自己不会触发
 * 平台长按反馈的机制；从 [View.OnLongClickListener] 或 `AdapterView.OnItemLongClickListener`
 * 调用且回调返回 `true` 时传 `false`，平台已经触发过同样的反馈，避免双震。
 */
@JvmOverloads
fun showTooltipIfPresent(
  context: Context,
  anchor: View,
  category: String,
  tag: String,
  playHapticFeedback: Boolean = true,
) {
  if (tag.isBlank() || !ToolTipManager.canShowPopup(context, anchor)) {
    return
  }
  if (playHapticFeedback) {
    anchor.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
  }
  ToolTipManager.showTooltip(context, anchor, category, tag)
}

/** 显示 IDE 分类（[TooltipCategory.IDE]）下 [tag] 的 tooltip。 */
@JvmOverloads
fun showIdeCategoryTooltipIfPresent(
  context: Context,
  anchor: View,
  tag: String,
  playHapticFeedback: Boolean = true,
) = showTooltipIfPresent(context, anchor, TooltipCategory.IDE, tag, playHapticFeedback)

/**
 * 按住多久才显示帮助（毫秒）：平台长按时长的两倍，下限 800ms。平台默认 400ms 太短，
 * 按住想操作控件时会先弹出帮助（ADFA-5554）。不会短于平台值——那是无障碍里的
 * 「触摸和按住延迟」，用户调长是有意的。
 */
fun longPressHelpTimeoutMillis(
  platformTimeoutMillis: Long = ViewConfiguration.getLongPressTimeout().toLong(),
): Long = maxOf(platformTimeoutMillis * PLATFORM_TIMEOUT_MULTIPLE, MIN_HOLD_MILLIS)

private const val MIN_HOLD_MILLIS = 800L
private const val PLATFORM_TIMEOUT_MULTIPLE = 2L

/**
 * 按住 [holdMillis] 后在 [tooltipTag] 上显示 [tooltipCategory] 的 tooltip；更短的按压仍作为
 * 普通点击继续传给控件。
 *
 * <p>计时由本函数负责而不是框架的 `setOnLongClickListener`（400ms 默认、会吞掉点击）；普通点击
 * 在抬起时由 [HoldTouchListener] 调用 `performClick`。长按监听器仍会安装，供 TalkBack 的
 * `performLongClick` 直接触发帮助。
 *
 * <p>装在 [ViewGroup] 上时只会收到子视图没有消费的触摸，可以安全用在卡片容器上。
 */
fun View.displayTooltipOnLongPress(
  context: Context,
  tooltipTag: String,
  tooltipCategory: String = TooltipCategory.IDE,
  holdMillis: Long = longPressHelpTimeoutMillis(),
) {
  if (tooltipTag.isBlank()) {
    // 空白 tag 表示不再有帮助：必须清掉旧监听器，否则它会继续吞掉触摸。
    clearLongPressHelp()
    return
  }

  setOnLongClickListener {
    showTooltipIfPresent(context, this, tooltipCategory, tooltipTag, playHapticFeedback = false)
    true
  }

  performOnHold(holdMillis) { showTooltipIfPresent(context, this, tooltipCategory, tooltipTag) }
}

/**
 * 按住 [holdMillis] 后调用 [onHold]；更短的按压不拦截点击。
 *
 * <p>与 [displayTooltipOnLongPress] 分开是为了让计时逻辑可在无设备环境单测
 * （[ToolTipManager] 会访问设备上的文档库）。
 */
fun View.performOnHold(
  holdMillis: Long = longPressHelpTimeoutMillis(),
  onHold: () -> Unit,
) {
  clearOnHold()
  val listener = HoldTouchListener(this, holdMillis, onHold)
  setTag(R.id.tooltip_hold_listener, listener)
  setOnTouchListener(listener)
}

/** 取消该视图的长按/按住帮助，并停止正在计时的按压。 */
fun View.clearLongPressHelp() {
  setOnLongClickListener(null)
  isLongClickable = false
  clearOnHold()
}

/** 只撤销 [performOnHold] 安装的触摸监听器，不影响视图上的其他触摸监听器。 */
fun View.clearOnHold() {
  val hold = getTag(R.id.tooltip_hold_listener) as? HoldTouchListener ?: return
  hold.cancel()
  setTag(R.id.tooltip_hold_listener, null)
  setOnTouchListener(null)
}

/**
 * 为视图计时「按住」并在期间接管框架原本的按压处理（按压态、取消、点击）。
 *
 * <p>独立成类以便外部取消正在计时的按住（定时器挂在主线程队列上，视图被移出后仍会触发）。
 */
private class HoldTouchListener(
  private val view: View,
  private val holdMillis: Long,
  private val onHold: () -> Unit,
) : View.OnTouchListener {
  private val handler = Handler(Looper.getMainLooper())
  private val slop = ViewConfiguration.get(view.context).scaledTouchSlop

  private var held = false
  private var holding = false
  private var pendingPress: Runnable? = null
  private var pendingClick: Runnable? = null

  private val fire =
    Runnable {
      held = true
      releasePress()
      onHold()
    }

  fun cancel() {
    holding = false
    handler.removeCallbacks(fire)
    releasePress()
    pendingClick?.let(handler::removeCallbacks)
    pendingClick = null
  }

  private fun releasePress() {
    pendingPress?.let(handler::removeCallbacks)
    pendingPress = null
    view.isPressed = false
  }

  private fun isInScrollingContainer(): Boolean {
    var parent = view.parent
    while (parent is ViewGroup) {
      if (parent.shouldDelayChildPressedState()) {
        return true
      }
      parent = parent.parent
    }
    return false
  }

  private fun isInside(
    x: Float,
    y: Float,
  ): Boolean = x >= -slop && y >= -slop && x < view.width + slop && y < view.height + slop

  override fun onTouch(
    v: View,
    event: MotionEvent,
  ): Boolean {
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        held = false
        holding = true
        val x = event.x
        val y = event.y
        val press =
          Runnable {
            pendingPress = null
            v.isPressed = true
            v.drawableHotspotChanged(x, y)
          }
        if (isInScrollingContainer()) {
          pendingPress = press
          handler.postDelayed(press, ViewConfiguration.getTapTimeout().toLong())
        } else {
          press.run()
        }
        handler.postDelayed(fire, holdMillis)
      }

      MotionEvent.ACTION_POINTER_DOWN -> {
        holding = false
        handler.removeCallbacks(fire)
        releasePress()
      }

      MotionEvent.ACTION_MOVE -> {
        if (holding && !isInside(event.x, event.y)) {
          holding = false
          handler.removeCallbacks(fire)
          releasePress()
        }
      }

      MotionEvent.ACTION_UP -> {
        handler.removeCallbacks(fire)
        releasePress()
        if (holding && !held && v.isClickable) {
          val click =
            Runnable {
              pendingClick = null
              v.performClick()
            }
          pendingClick = click
          handler.post(click)
        }
        holding = false
      }

      MotionEvent.ACTION_CANCEL -> {
        holding = false
        handler.removeCallbacks(fire)
        releasePress()
      }
    }
    return true
  }
}
