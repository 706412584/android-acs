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
package com.tom.rv2ide.preferences

import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout.LayoutParams
import androidx.lifecycle.lifecycleScope
import com.tom.rv2ide.R as AppR
import com.tom.rv2ide.actions.etc.FindInFileAction
import com.tom.rv2ide.actions.etc.FindInProjectAction
import com.tom.rv2ide.actions.file.CloseFileAction
import com.tom.rv2ide.actions.file.SaveFileAction
import com.tom.rv2ide.actions.sidebar.FileTreeSidebarAction
import com.tom.rv2ide.actions.sidebar.PreferencesSidebarAction
import com.tom.rv2ide.commands.DismissCommand
import com.tom.rv2ide.commands.FindFilesCommand
import com.tom.rv2ide.commands.MainCloneRepositoryCommand
import com.tom.rv2ide.commands.MainCreateProjectCommand
import com.tom.rv2ide.commands.MainOpenProjectCommand
import com.tom.rv2ide.commands.MainPreferencesCommand
import com.tom.rv2ide.commands.OpenKeymapFileCommand
import com.tom.rv2ide.commands.OpenTerminalCommand
import com.tom.rv2ide.commands.ShowBottomPanelCommand
import com.tom.rv2ide.commands.ShowSidebarCommand
import com.tom.rv2ide.fragments.IDEPreferencesFragment
import com.tom.rv2ide.shortcuts.ShortcutContext
import com.tom.rv2ide.ui.WorkspacePage
import android.widget.Toast
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tom.rv2ide.resources.R.drawable
import com.tom.rv2ide.resources.R.string
import com.tom.rv2ide.shortcuts.Keybinding
import com.tom.rv2ide.shortcuts.KeymapHolder
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.parcelize.Parcelize

/**
 * 键位设置页（03 Phase 2）：打开/创建用户键位文件，查看当前生效绑定与解析问题。
 */
@Parcelize
class KeyboardShortcutsScreen(
    override val key: String = "idepref_keymap",
    override val title: Int = string.settings_keymap_title,
    override val summary: Int? = string.settings_keymap_summary,
    override val icon: Int? = drawable.ic_keyboard,
    override val children: List<IPreference> = mutableListOf(),
) : IPreferenceScreen() {

  init {
    addPreference(OpenKeymapFilePreference())
    addPreference(ActiveKeybindingsPreference())
    addPreference(KeymapProblemsPreference())
  }
}

@Parcelize
private class OpenKeymapFilePreference(
    override val key: String = "idepref_keymap_open_file",
    override val title: Int = string.settings_keymap_open_file,
    override val summary: Int? = string.settings_keymap_summary_open,
) : SimplePreference() {

  override fun onPreferenceClick(preference: Preference): Boolean {
    val context = preference.context
    KeymapHolder.applicationScope.launch {
      val file = KeymapHolder.store.userFile()
      val result = withContext(Dispatchers.IO) { ensureKeymapFile(file) }
      withContext(Dispatchers.Main) {
        when {
          file == null -> Toast.makeText(context, string.msg_keymap_file_create_failed, Toast.LENGTH_SHORT).show()
          result -> Toast.makeText(context, context.getString(string.msg_keymap_file_path, file.absolutePath), Toast.LENGTH_LONG).show()
          else -> Toast.makeText(context, string.msg_keymap_file_create_failed, Toast.LENGTH_SHORT).show()
        }
      }
    }
    return true
  }
}

@Parcelize
private class ActiveKeybindingsPreference(
    override val key: String = "idepref_keymap_bindings",
    override val title: Int = string.settings_keymap_bindings_title,
) : SimplePreference() {

  override fun onPreferenceClick(preference: Preference): Boolean {
    val context = preference.context
    KeymapHolder.applicationScope.launch {
      withContext(Dispatchers.IO) { KeymapHolder.store.reloadIfChanged() }
      val lines = KeymapHolder.store.keymap.activeBindings().map(::formatBinding)
      withContext(Dispatchers.Main) {
        MaterialAlertDialogBuilder(context)
            .setTitle(string.settings_keymap_bindings_title)
            .setMessage(if (lines.isEmpty()) context.getString(string.settings_keymap_no_problems) else lines.joinToString("\n"))
            .setPositiveButton(android.R.string.ok, null)
            .show()
      }
    }
    return true
  }
}

@Parcelize
private class KeymapProblemsPreference(
    override val key: String = "idepref_keymap_problems",
    override val title: Int = string.settings_keymap_conflicts_title,
) : SimplePreference() {

  override fun onPreferenceClick(preference: Preference): Boolean {
    val context = preference.context
    KeymapHolder.applicationScope.launch {
      withContext(Dispatchers.IO) { KeymapHolder.store.reloadIfChanged() }
      val problems = KeymapHolder.store.lastReport?.problems.orEmpty()
      val message =
          if (problems.isEmpty()) {
            context.getString(string.settings_keymap_no_problems)
          } else {
            problems.joinToString("\n") { problem ->
              context.getString(
                  string.msg_keymap_file_problem,
                  problem.entryIndex?.let { "#$it" } ?: "-",
                  problem.message,
              )
            }
          }
      withContext(Dispatchers.Main) {
        MaterialAlertDialogBuilder(context)
            .setTitle(string.settings_keymap_conflicts_title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
      }
    }
    return true
  }
}

private fun ensureKeymapFile(file: File?): Boolean {
  if (file == null) return false
  return try {
    file.parentFile?.mkdirs()
    Files.write(
        file.toPath(),
        EMPTY_KEYMAP.toByteArray(),
        StandardOpenOption.CREATE_NEW,
        StandardOpenOption.WRITE,
    )
    true
  } catch (_: FileAlreadyExistsException) {
    true
  } catch (_: IOException) {
    false
  }
}

private const val EMPTY_KEYMAP = """{"version": 1, "bindings": []}"""

private fun formatStrokes(binding: Keybinding) =
      binding.sequence.strokes.joinToString(" ") { stroke ->
        buildString {
          if (stroke.modifiers.ctrl) append("Ctrl+")
          if (stroke.modifiers.shift) append("Shift+")
          if (stroke.modifiers.alt) append("Alt+")
          if (stroke.modifiers.meta) append("Meta+")
          append(KeyEvent.keyCodeToString(stroke.keyCode).removePrefix("KEYCODE_"))
        }
      }

private fun Keybinding.titleRes(): Int? = when (target) {
  SaveFileAction.ID -> AppR.string.ws_save_all
  CloseFileAction.ID -> string.action_closeThis
  FindFilesCommand.ID -> string.command_find_files
  FindInFileAction.ID -> string.menu_find_file
  FindInProjectAction.ID -> string.menu_find_project
  OpenTerminalCommand.ID -> string.command_open_terminal
  PreferencesSidebarAction.ID -> string.ide_preferences
  ShowSidebarCommand.ID -> if (rawArguments[ShowSidebarCommand.PARAM_DESTINATION] == FileTreeSidebarAction.ID)
      string.msg_file_tree else string.command_show_sidebar
  ShowBottomPanelCommand.ID -> if (rawArguments[ShowBottomPanelCommand.PARAM_TAB] == "buildOutput")
      string.build_output else string.command_show_bottom_panel
  DismissCommand.ID -> string.command_dismiss
  OpenKeymapFileCommand.ID -> string.command_open_keymap_file
  MainCreateProjectCommand.COMMAND_ID -> string.command_main_create_project
  MainOpenProjectCommand.COMMAND_ID -> string.command_main_open_project
  MainCloneRepositoryCommand.COMMAND_ID -> string.command_main_clone_repository
  MainPreferencesCommand.COMMAND_ID -> string.command_main_preferences
  else -> null
}

internal fun IDEPreferencesFragment.keymapPanel(): View {
  lateinit var page: WorkspacePage
  var filter = 0
  val store = KeymapHolder.store
  val labels = listOf(AppR.string.ws_all, AppR.string.ws_editor, AppR.string.ws_home, AppR.string.ws_other_keys)
  fun render() = with(page.ui) {
    page.list.removeAllViews()
    page.item(row(getString(string.settings_keymap_open_file), "keybindings.json", AppR.drawable.ic_file) {
      findPreference<Preference>("idepref_keymap_open_file")?.performClick()
    }.apply { background = style.ripple(style.shape(style.focus, stroke = style.tint)) })
    val errors = store.lastReport?.problems.orEmpty().size
    if (errors > 0) page.item(detail(getString(AppR.string.ws_key_errors, errors), true).apply {
      setTextColor(style.error)
      setOnClickListener { findPreference<Preference>("idepref_keymap_problems")?.performClick() }
    })
    val query = page.query
    val matches = store.keymap.activeBindings().filter { binding ->
      val title = binding.titleRes()?.let { getString(it) }.orEmpty()
      title.contains(query, true) || binding.target.contains(query, true) || formatStrokes(binding).contains(query, true)
    }
    var count = 0
    for (index in 1..3) {
      if (filter != 0 && filter != index) continue
      val group = matches.filter {
        when (index) {
          1 -> ShortcutContext.EDITOR in it.contexts
          2 -> ShortcutContext.MAIN in it.contexts
          else -> it.contexts.none { scope -> scope == ShortcutContext.EDITOR || scope == ShortcutContext.MAIN }
        }
      }
      if (group.isEmpty()) continue
      count += group.size
      page.list.addView(label(getString(labels[index]), bold = true).apply { setPadding(0, dp(10), 0, dp(8)) })
      group.forEachIndexed { i, binding ->
        page.list.addView(line().apply {
          background = style.row(i == 0, i == group.lastIndex)
          minimumHeight = dp(54)
          setPadding(dp(13), dp(9), dp(13), dp(9))
          val name = binding.titleRes()?.let { getString(it) } ?: binding.target
          addView(label(name, 15, style.ink, true), weight())
          val keys = formatStrokes(binding)
          fun keycap(value: String) = label(value, 12, style.ink).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            maxWidth = dp(158)
            setPadding(dp(6), dp(4), dp(6), dp(4))
            background = style.shape(style.card, 6, style.edge)
          }
          val caps = line().apply {
            contentDescription = keys
            keys.split('+').forEachIndexed { index, key ->
              addView(keycap(key), LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                if (index > 0) marginStart = dp(4)
              })
            }
          }
          caps.measure(0, 0)
          addView(if (' ' in keys || caps.measuredWidth > dp(158)) keycap(keys) else caps)
          setOnClickListener {
            sheet(name, binding.target, drawable.ic_keyboard) { addView(detail(formatBinding(binding))) }
          }
        })
      }
    }
    if (count == 0) page.message(getString(AppR.string.ws_none))
  }
  fun refresh() {
    viewLifecycleOwner.lifecycleScope.launch {
      withContext(Dispatchers.IO) { store.reloadIfChanged() }
      render()
    }
  }
  page = WorkspacePage(requireActivity(), string.settings_keymap_title, AppR.string.ws_keys_search, ::render)
  page.root.fitsSystemWindows = false
  page.header.visibility = View.GONE
  page.summary.removeAllViews()
  with(page.ui) {
    page.summary.addView(filters(labels.take(3).map { getString(it) }) { filter = it; render() }, weight())
    page.summary.addView(icon(AppR.drawable.ic_refresh, AppR.string.ws_refresh, ::refresh))
  }
  refresh()
  return page.root
}

private fun formatBinding(binding: Keybinding): String {
  val contexts = binding.contexts.joinToString(",") { it.name }
  return "${formatStrokes(binding)} -> ${binding.target} [$contexts]"
}
