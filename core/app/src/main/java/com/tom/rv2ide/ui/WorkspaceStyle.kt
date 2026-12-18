package com.tom.rv2ide.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.color.MaterialColors
import com.google.android.material.textfield.TextInputLayout
import com.tom.rv2ide.R
import com.tom.rv2ide.ui.themes.IDETheme
import com.tom.rv2ide.ui.themes.IThemeManager
import kotlin.math.roundToInt

/** 只给工作区页面着色，避免改写宿主 Activity 中的编辑器和主页主题。 */
internal class WorkspaceStyle(private val context: Context) {
  private val sunny = IThemeManager.getInstance().getCurrentTheme() == IDETheme.SUNNY_GLOW
  private fun attr(id: Int) = MaterialColors.getColor(context, id, "WorkspaceStyle")
  private val dark = ColorUtils.calculateLuminance(attr(R.attr.colorSurface)) < .5
  private fun tone(light: Int, night: Int, fallback: Int): Int =
      if (sunny) Color.BLACK or (if (dark) night else light) else attr(fallback)

  val page = tone(0xf7f1e8, 0x1e1b19, R.attr.colorSurface)
  val card = tone(0xfffdfa, 0x34302e, R.attr.colorSurfaceContainerLowest)
  val low = tone(0xeee7dd, 0x393431, R.attr.colorSurfaceContainerHigh)
  val ink = tone(0x28211b, 0xf8efe8, R.attr.colorOnSurface)
  val muted = tone(0x776b60, 0xc1b5aa, R.attr.colorOnSurfaceVariant)
  val line = tone(0xe9e1d6, 0x4a4440, R.attr.colorOutlineVariant)
  val edge = tone(0xd6c9ba, 0x645a52, R.attr.colorOutline)
  val hot = tone(0xab4614, 0xffc398, R.attr.colorPrimary)
  val tint = tone(0xfbe4d1, 0x574132, R.attr.colorPrimaryContainer)
  val focus = tone(0xfff2e4, 0x423128, R.attr.colorSurfaceContainer)
  val rim = tone(0xecac7c, 0xab825f, R.attr.colorPrimary)
  val fill = tone(0xc85820, 0xeac09e, R.attr.colorPrimary)
  val onFill = tone(0xffffff, 0x382113, R.attr.colorOnPrimary)
  val ok = tone(0x287658, 0x92ddbc, R.attr.colorSecondary)
  val mint = tone(0xe1f2e8, 0x28483d, R.attr.colorSecondaryContainer)
  val blue = tone(0x3d6fa4, 0xa1cafa, R.attr.colorTertiary)
  val ice = tone(0xe4effb, 0x2e4156, R.attr.colorTertiaryContainer)
  val violet = tone(0x7965a7, 0xc1b8fa, R.attr.colorSecondary)
  val lilac = tone(0xede8f9, 0x443d59, R.attr.colorSecondaryContainer)
  val error = attr(R.attr.colorError)
  val dangerTint = attr(R.attr.colorErrorContainer)
  fun dp(value: Int) = (context.resources.displayMetrics.density * value).roundToInt()

  fun shape(color: Int, radius: Int = 18, stroke: Int? = null, top: Boolean = true,
      bottom: Boolean = true) = GradientDrawable().apply {
    setColor(color)
    val r = dp(radius).toFloat()
    cornerRadii = FloatArray(8) { if (if (it < 4) top else bottom) r else 0f }
    if (stroke != null) setStroke(dp(1), stroke)
  }

  fun ripple(content: Drawable) =
      RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(hot, 32)), content, null)

  fun row(first: Boolean, last: Boolean, color: Int = card): Drawable {
    val surface = shape(color, top = first, bottom = last)
    if (last) return ripple(surface)
    return ripple(LayerDrawable(arrayOf(surface, ColorDrawable(line))).apply {
      setLayerGravity(1, Gravity.BOTTOM or Gravity.FILL_HORIZONTAL)
      setLayerHeight(1, (dp(1) / 2).coerceAtLeast(1))
      setLayerInsetRelative(1, dp(12), 0, 0, 0)
    })
  }

  fun banner(illustration: Int = R.drawable.workspace_sunrise): Drawable {
    val base = shape(tint)
    if (!sunny) return ripple(base)
    base.colors = intArrayOf(tint, if (dark) 0xff664532.toInt() else 0xffffe3bc.toInt())
    base.orientation = GradientDrawable.Orientation.LEFT_RIGHT
    return ripple(LayerDrawable(arrayOf(base, context.getDrawable(illustration)!!)).apply {
      setLayerGravity(1, Gravity.END or Gravity.BOTTOM)
    })
  }

  fun state(enabled: Int, fallback: Int, flag: Int = android.R.attr.state_enabled) =
      ColorStateList(arrayOf(intArrayOf(flag), intArrayOf()), intArrayOf(enabled, fallback))

  fun button(view: MaterialButton, color: Int = fill, text: Int = onFill) = with(view) {
    cornerRadius = dp(16)
    backgroundTintList = state(color, ColorUtils.blendARGB(page, color, .24f))
    setTextColor(state(text, ColorUtils.blendARGB(page, ink, .74f)))
    if (color == fill) setTypeface(typeface, android.graphics.Typeface.BOLD)
    if (iconGravity == MaterialButton.ICON_GRAVITY_START) iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
    iconTint = textColors
    isAllCaps = false
    minimumHeight = dp(48)
  }

  fun chip(view: Chip) = with(view) {
    isCheckedIconVisible = false
    chipBackgroundColor = state(tint, low, android.R.attr.state_checked)
    chipStrokeColor = state(rim, Color.TRANSPARENT, android.R.attr.state_checked)
    chipStrokeWidth = dp(1).toFloat()
    setTextColor(state(hot, muted, android.R.attr.state_checked))
    textSize = 13f
    chipMinHeight = dp(34).toFloat()
    shapeAppearanceModel = shapeAppearanceModel.withCornerSize(dp(17).toFloat())
    chipStartPadding = dp(7).toFloat()
    chipEndPadding = chipStartPadding
    textStartPadding = 0f
    textEndPadding = 0f
  }

  fun field(view: TextInputLayout) = with(view) {
    val r = dp(14).toFloat()
    setBoxCornerRadii(r, r, r, r)
    boxBackgroundColor = card
    setBoxStrokeColorStateList(ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf(-android.R.attr.state_enabled),
            intArrayOf(android.R.attr.state_hovered), intArrayOf()), intArrayOf(hot, line, rim, edge)))
    defaultHintTextColor = ColorStateList.valueOf(muted)
    editText?.apply {
      setTextColor(state(ink, muted))
      setHintTextColor(muted)
      textSize = 14f
      minHeight = dp(48)
      setPaddingRelative(paddingStart, dp(10), paddingEnd, dp(10))
    }
  }
}
