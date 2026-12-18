package com.tom.rv2ide.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.LifecycleOwner
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.tom.rv2ide.R
import com.tom.rv2ide.services.AssistantOverlayService
import com.tom.rv2ide.utils.Environment
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

internal class WorkspaceViews(val context: Context) {
  val style = WorkspaceStyle(context)
  fun dp(n: Int) = style.dp(n)
  fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
  fun line() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
  fun weight() = LayoutParams(0, WRAP_CONTENT, 1f)

  fun label(value: CharSequence, size: Int = 13, color: Int = style.muted, bold: Boolean = false) =
      TextView(context).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setLineSpacing(dp(2).toFloat(), 1f)
      }

  fun icon(res: Int, description: Int, click: () -> Unit) = ImageButton(context).apply {
    setImageResource(res)
    imageTintList = ColorStateList.valueOf(style.ink)
    background = style.ripple(style.shape(Color.TRANSPARENT, 24))
    contentDescription = context.getString(description)
    layoutParams = LayoutParams(dp(44), dp(48))
    setOnClickListener { click() }
  }

  fun button(title: Int, primary: Boolean = true, click: () -> Unit) = MaterialButton(context).apply {
    setText(title)
    if (primary) style.button(this) else style.button(this, style.low, style.ink)
    setPaddingRelative(dp(14), 0, dp(14), 0)
    insetTop = 0
    insetBottom = 0
    setOnClickListener { click() }
  }

  fun action(title: Int, click: () -> Unit) = label(context.getString(title), 14, style.hot, true).apply {
    gravity = Gravity.CENTER
    minHeight = dp(46)
    setPaddingRelative(dp(8), 0, dp(8), 0)
    background = style.ripple(style.shape(Color.TRANSPARENT, 12))
    setOnClickListener { click() }
  }

  fun moreActions(click: () -> Unit) = label("⋮", 22, style.ink, true).apply {
    contentDescription = context.getString(R.string.ws_more)
    gravity = Gravity.CENTER
    minWidth = dp(44)
    minHeight = dp(48)
    background = style.ripple(style.shape(Color.TRANSPARENT, 22))
    setOnClickListener { click() }
  }

  fun row(title: CharSequence, subtitle: CharSequence, image: Int, tint: Int = style.hot,
      surface: Int = style.tint, first: Boolean = true, last: Boolean = true,
      end: View? = null, click: () -> Unit) = line().apply {
    background = style.row(first, last)
    setPaddingRelative(dp(12), dp(11), dp(8), dp(11))
    minimumHeight = dp(60)
    addView(ImageView(context).apply {
      setImageResource(image)
      imageTintList = ColorStateList.valueOf(tint)
      background = style.shape(surface, 12)
      setPadding(dp(7), dp(7), dp(7), dp(7))
    }, dp(38), dp(38))
    addView(column().apply {
      setPaddingRelative(dp(11), 0, dp(6), 0)
      addView(label(title, 16, style.ink, true))
      if (subtitle.isNotEmpty()) addView(label(subtitle).apply { setPadding(0, dp(3), 0, 0) })
    }, weight())
    addView(end ?: ImageView(context).apply {
      setImageResource(R.drawable.ic_chevron_right)
      imageTintList = ColorStateList.valueOf(style.muted)
      layoutParams = LayoutParams(dp(20), dp(20))
    })
    setOnClickListener { click() }
  }

  fun filters(names: List<String>, select: (Int) -> Unit): HorizontalScrollView {
    val group = RadioGroup(context).apply {
      orientation = LinearLayout.HORIZONTAL
      isMeasureWithLargestChildEnabled = true
      setPadding(0, dp(7), 0, dp(7))
      names.forEachIndexed { index, name ->
        addView(RadioButton(context).apply {
          id = View.generateViewId()
          buttonDrawable = null
          text = name
          textSize = 13f
          isSingleLine = true
          gravity = Gravity.CENTER
          minHeight = dp(34)
          setPadding(dp(8), dp(6), dp(8), dp(6))
          setTextColor(style.state(style.hot, style.muted, android.R.attr.state_checked))
          background = style.ripple(StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_checked), style.shape(style.tint, 17, style.rim))
            addState(intArrayOf(), style.shape(style.low, 17))
          })
        }, RadioGroup.LayoutParams(0, WRAP_CONTENT, 1f).apply { if (index > 0) marginStart = dp(6) })
      }
      check(getChildAt(0).id)
      setOnCheckedChangeListener { parent, id -> select(parent.indexOfChild(parent.findViewById(id))) }
    }
    return HorizontalScrollView(context).apply {
      isFillViewport = true
      isHorizontalScrollBarEnabled = false
      addView(group)
    }
  }

  fun sheet(title: String, subtitle: String, image: Int, confirm: Int? = null,
      onConfirm: () -> Unit = {}, content: LinearLayout.(BottomSheetDialog) -> Unit): BottomSheetDialog {
    val dialog = BottomSheetDialog(context)
    val body = column().apply {
      background = style.shape(style.page, 26, bottom = false)
      setPadding(dp(17), dp(8), dp(17), dp(16))
      addView(View(context).apply { background = style.shape(style.edge, 2) },
          LayoutParams(dp(36), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL })
      addView(row(title, subtitle, image, end = icon(R.drawable.ic_close, android.R.string.cancel) {
        dialog.cancel()
      }) {}.apply {
        background = null
        isClickable = false
        setPadding(0, dp(8), 0, dp(8))
      })
      val items = column().apply { content(dialog) }
      addView(ScrollView(context).apply { addView(items) }, LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
      addView(line().apply {
        setPadding(0, dp(14), 0, 0)
        addView(button(android.R.string.cancel, false) { dialog.cancel() },
            if (confirm == null) weight() else LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        if (confirm != null) addView(button(confirm) {
          onConfirm()
          dialog.dismiss()
        }, weight().apply { marginStart = dp(12) })
      })
    }
    dialog.setContentView(body)
    (body.parent as View).setBackgroundColor(Color.TRANSPARENT)
    dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
    (context as? LifecycleOwner)?.let { AssistantOverlayService.suppressWhileShown(dialog, it, "workspace-sheet") }
    dialog.show()
    return dialog
  }

  suspend fun confirm(title: String, subtitle: String, image: Int, action: Int,
      content: LinearLayout.() -> Unit): Boolean = suspendCancellableCoroutine { cont ->
    val dialog = sheet(title, subtitle, image, action, { if (cont.isActive) cont.resume(true) }) { content() }
    dialog.setOnDismissListener { if (cont.isActive) cont.resume(false) }
    cont.invokeOnCancellation { dialog.dismiss() }
  }

  fun showRunHelp(anchor: View) {
    val body = column().apply {
      setPadding(dp(14), dp(6), dp(12), dp(6))
    }
    val width = minOf(anchor.rootView.width - dp(24), dp(314))
    val popup = android.widget.PopupWindow(body, width, WRAP_CONTENT, true).apply {
      setBackgroundDrawable(style.shape(style.card, 18, style.edge))
      elevation = dp(8).toFloat()
      isOutsideTouchable = true
    }
    body.addView(row(context.getString(R.string.ws_build), "", R.drawable.ic_run_outline, style.ok, style.mint,
        end = icon(R.drawable.ic_close, android.R.string.cancel) { popup.dismiss() }) {}.apply {
      background = null
      isClickable = false
      setPadding(0, 0, 0, 0)
    })
    body.addView(label(context.getString(R.string.ws_run_summary), 14, style.ink))
    val details = label(context.getString(R.string.ws_run_details)).apply {
      setPadding(0, dp(8), 0, 0)
      visibility = View.GONE
    }
    body.addView(details)
    body.addView(View(context).apply { setBackgroundColor(style.line) },
        LayoutParams(MATCH_PARENT, dp(1)).apply { topMargin = dp(10) })
    body.addView(line().apply {
      val expand = action(R.string.ws_expand) {}
      val arrow = context.getDrawable(R.drawable.ic_chevron_down)?.mutate()?.apply {
        setTint(style.hot)
        setBounds(0, 0, dp(18), dp(18))
      }
      expand.setCompoundDrawablesRelative(null, null, arrow, null)
      expand.setOnClickListener {
        val show = details.visibility != View.VISIBLE
        details.visibility = if (show) View.VISIBLE else View.GONE
        expand.setText(if (show) R.string.ws_collapse else R.string.ws_expand)
        expand.setCompoundDrawablesRelative(null, null, if (show) null else arrow, null)
        popup.update(width, WRAP_CONTENT)
      }
      addView(expand, weight())
      addView(action(R.string.ws_local_docs) {
        popup.dismiss()
        context.startActivity(android.content.Intent(context, com.tom.rv2ide.activities.HelpActivity::class.java)
            .putExtra(com.tom.rv2ide.activities.HelpActivity.EXTRA_BUILD_GUIDE, true))
      }, weight())
    })
    popup.showAsDropDown(anchor, 0, dp(4), Gravity.END)
  }

  fun confirmBackup(project: File, write: (File) -> Unit) {
    val directory = File(Environment.PROJECTS_DIR, "backed_up_projects")
    val time = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
    val file = File(directory, "${project.name}_backup_$time.zip")
    sheet(context.getString(R.string.ws_backup), "${project.name} · ZIP", R.drawable.ic_folder,
        R.string.ws_backup_now, { write(file) }) {
      addView(detail(context.getString(R.string.ws_backup_file, directory.absolutePath, file.name)))
      addView(detail(context.getString(R.string.ws_exclusions)))
      addView(detail(context.getString(R.string.ws_backup_privacy), true))
    }
  }

  fun detail(value: String, notice: Boolean = false) = label(value, 14,
      if (notice) style.hot else style.ink).apply {
    background = style.shape(if (notice) style.focus else style.card, 16)
    setPadding(dp(14), dp(12), dp(14), dp(12))
    layoutParams = LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) }
  }
}

/** 管理页共用固定标题、搜索和操作区，中间列表独立滚动。 */
internal class WorkspacePage(activity: ComponentActivity, title: Int, hint: Int, changed: () -> Unit) {
  val ui = WorkspaceViews(activity)
  val header = ui.line()
  val root = FrameLayout(activity).apply {
    fitsSystemWindows = true
    setBackgroundColor(ui.style.page)
  }
  val panel = ui.column()
  val list = ui.column()
  val summary = ui.line()
  val count = ui.label("", 13, ui.style.muted, true)
  val search: TextInputEditText
  val query get() = search.text.toString().trim()

  init {
    val pad = ui.dp(17)
    root.addView(panel)
    header.addView(ui.icon(R.drawable.ic_arrow_back, R.string.back) {
      activity.onBackPressedDispatcher.onBackPressed()
    })
    header.addView(ui.label(activity.getString(title), 21, ui.style.ink, true), ui.weight())
    header.setPaddingRelative(0, ui.dp(6), pad, ui.dp(6))
    panel.addView(header)
    val field = LayoutInflater.from(activity).inflate(R.layout.layout_settings_search, panel, false)
    field.setPadding(pad, 0, pad, ui.dp(6))
    ui.style.field(field.findViewById(R.id.settings_search_box))
    search = field.findViewById(R.id.settings_search_input)
    search.setHint(hint)
    search.doAfterTextChanged { changed() }
    panel.addView(field)
    summary.addView(count, ui.weight())
    summary.minimumHeight = ui.dp(40)
    summary.setPaddingRelative(pad, 0, pad, 0)
    panel.addView(summary)
    list.setPadding(pad, ui.dp(4), pad, ui.dp(16))
    panel.addView(ScrollView(activity).apply { addView(list) }, LayoutParams(MATCH_PARENT, 0, 1f))
  }

  fun footer(title: Int, icon: Int, click: () -> Unit) {
    panel.addView(ui.button(title, click = click).apply {
      setIconResource(icon)
      iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
    }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
      setMargins(ui.dp(17), ui.dp(8), ui.dp(17), ui.dp(16))
    })
  }

  fun item(view: View) {
    list.addView(view, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = ui.dp(10) })
  }

  fun message(text: String) {
    item(ui.label(text, 14).apply {
      gravity = Gravity.CENTER
      setPadding(ui.dp(12), ui.dp(24), ui.dp(12), ui.dp(24))
    })
  }
}
