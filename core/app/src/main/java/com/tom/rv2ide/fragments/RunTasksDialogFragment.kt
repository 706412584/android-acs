/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.fragments

import android.app.Dialog
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.util.DisplayMetrics
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.MarginLayoutParams
import androidx.core.view.WindowInsetsCompat.Type.navigationBars
import androidx.core.view.WindowInsetsCompat.Type.statusBars
import androidx.core.view.updateLayoutParams
import androidx.core.view.updateMargins
import androidx.core.view.updatePadding
import androidx.core.view.isVisible
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.tom.rv2ide.ui.WorkspaceViews
import androidx.fragment.app.viewModels
import androidx.transition.TransitionManager
import com.blankj.utilcode.util.ThreadUtils
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.transition.MaterialSharedAxis
import com.tom.rv2ide.R.string
import com.tom.rv2ide.adapters.RunTasksListAdapter
import com.tom.rv2ide.databinding.LayoutRunTaskBinding
import com.tom.rv2ide.databinding.LayoutRunTaskDialogBinding
import com.tom.rv2ide.lookup.Lookup
import com.tom.rv2ide.models.Checkable
import com.tom.rv2ide.projects.GradleProject
import com.tom.rv2ide.projects.IProjectManager
import com.tom.rv2ide.projects.builder.BuildService
import com.tom.rv2ide.resources.R
import com.tom.rv2ide.services.builder.TaskBackendPrefs
import com.tom.rv2ide.tasks.executeAsync
import com.tom.rv2ide.tooling.api.models.GradleTask
import com.tom.rv2ide.utils.SingleTextWatcher
import com.tom.rv2ide.utils.doOnApplyWindowInsets
import com.tom.rv2ide.utils.flashError
import com.tom.rv2ide.utils.flashInfo
import com.tom.rv2ide.viewmodel.RunTasksViewModel
import org.slf4j.LoggerFactory

/**
 * A bottom sheet dialog fragment to show UI which allows the users to select and execute Gradle
 * tasks from the initialized project.
 *
 * @author Akash Yadav
 */
class RunTasksDialogFragment : BottomSheetDialogFragment() {

  private lateinit var binding: LayoutRunTaskDialogBinding
  private lateinit var run: LayoutRunTaskBinding
  private val viewModel: RunTasksViewModel by viewModels()

  companion object {
    private val log = LoggerFactory.getLogger(RunTasksDialogFragment::class.java)

    private const val CHILD_LOADING = 0
    private const val CHILD_TASKS = 1
    private const val CHILD_CONFIRMATION = 2
    private const val CHILD_PROJECT_NOT_INITIALIZED = 3

    // The minimum amount of time (in milliseconds) the adapter should wait after the query is
    // changed before starting any further filter request.
    // A too less value here will result in UI lags
    private const val SEARCH_DELAY = 500L
  }

  override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
    val dialog =
        object : BottomSheetDialog(requireContext(), theme) {
          override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            findViewById<View>(com.google.android.material.R.id.container)?.apply {
              doOnApplyWindowInsets { view, insets, _, margins ->
                insets.getInsets(statusBars() or navigationBars()).apply {
                  view.updateLayoutParams<MarginLayoutParams> {
                    updateMargins(top = margins.top + top)
                  }
                  binding.root.updatePadding(bottom = bottom)
                }
              }
            }
          }
        }
    dialog.behavior.maxHeight = (getWindowHeight() * 0.85).toInt()
    dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
    return dialog
  }

  override fun onCreateView(
      inflater: LayoutInflater,
      container: ViewGroup?,
      savedInstanceState: Bundle?,
  ): View {
    this.binding = LayoutRunTaskDialogBinding.inflate(inflater, container, false)
    this.run = this.binding.run
    return binding.root
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    with(WorkspaceViews(requireContext())) {
      binding.root.background = style.shape(style.page, 26, bottom = false)
      binding.taskHeader.addView(row(getString(string.ws_tasks), projectDirOrNull()?.name.orEmpty(),
          R.drawable.ic_run_tasks, end = icon(R.drawable.ic_close, android.R.string.cancel) { dismiss() }) {}.apply {
        background = null
        isClickable = false
        setPadding(0, dp(10), 0, dp(10))
      })
      style.field(run.searchInput)
      style.button(binding.exec)
      style.button(binding.confirm.cancel, style.low, style.ink)
      style.button(binding.confirm.taskBackend, style.tint, style.hot)
      binding.confirm.title.setTextColor(style.ink)
      binding.confirm.msg.apply {
        background = style.shape(style.card)
        setTextColor(style.ink)
        setPadding(dp(14), dp(14), dp(14), dp(14))
      }
      binding.selectedCount.setTextColor(style.ink)
      binding.runHint.setTextColor(style.muted)
      run.clearSelection.setTextColor(style.hot)
    }
    run.clearSelection.setOnClickListener {
      viewModel.tasks.forEach { it.isChecked = false }
      viewModel.selected.toList().forEach(viewModel::deselect)
      run.tasks.adapter?.notifyDataSetChanged()
      updateSelection()
    }
    binding.confirm.taskBackend.setOnClickListener { showTaskBackendChooser() }
    refreshTaskBackendButton()
    viewModel.observeDisplayedChild(viewLifecycleOwner) {
      val transition =
          MaterialSharedAxis(MaterialSharedAxis.X, it > this.binding.flipper.displayedChild)
      TransitionManager.beginDelayedTransition(this.binding.root, transition)
      this.binding.flipper.displayedChild = it
      binding.footer.isVisible = it == CHILD_TASKS || it == CHILD_CONFIRMATION
      binding.runHint.isVisible = it == CHILD_TASKS
      binding.exec.setText(if (it == CHILD_CONFIRMATION) string.run else string.ws_check_run)
      binding.exec.setIconResource(if (it == CHILD_CONFIRMATION) R.drawable.ic_run else com.tom.rv2ide.R.drawable.workspace_forward)
      updateSelection()
    }

    viewModel.observeQuery(viewLifecycleOwner) {
      val adapter = run.tasks.adapter as? RunTasksListAdapter? ?: return@observeQuery
      adapter.filter(it)
    }

    run.searchInput.editText?.addTextChangedListener(
        object : SingleTextWatcher() {
          val searchRunner = Runnable {
            viewModel.query = run.searchInput.editText?.text?.toString() ?: ""
          }

          override fun afterTextChanged(s: Editable?) {
            ThreadUtils.getMainHandler().removeCallbacks(searchRunner)
            ThreadUtils.runOnUiThreadDelayed(searchRunner, SEARCH_DELAY)
          }
        }
    )

    binding.exec.setOnClickListener {
      if (viewModel.selected.isEmpty()) {
        requireActivity().flashInfo(getString(string.msg_err_select_tasks))
        return@setOnClickListener
      }

      if (viewModel.displayedChild == CHILD_TASKS) {
        binding.confirm.msg.text =
            getString(R.string.msg_tasks_to_run, viewModel.getSelectedTaskPaths())
        viewModel.displayedChild = CHILD_CONFIRMATION
        return@setOnClickListener
      }

      if (viewModel.displayedChild == CHILD_CONFIRMATION) {
        val buildService =
            Lookup.getDefault().lookup(BuildService.KEY_BUILD_SERVICE)
                ?: run {
                  log.error("Cannot find build service")
                  return@setOnClickListener
                }

        if (!buildService.isToolingServerStarted()) {
          flashError(R.string.msg_tooling_server_unavailable)
          return@setOnClickListener
        }

        val toRun = viewModel.selected.toTypedArray()
        buildService.executeTasks(*toRun)
        dismiss()
      }
    }

    binding.confirm.cancel.setOnClickListener { viewModel.displayedChild = CHILD_TASKS }

    viewModel.displayedChild = CHILD_LOADING

    executeAsync({
      val workspace =
          IProjectManager.getInstance().getWorkspace()
              ?: return@executeAsync emptyList<Checkable<GradleTask>>()

      return@executeAsync workspace
          .getSubProjects()
          .flatMap<GradleProject, GradleTask> { it.tasks }
          .map<GradleTask, Checkable<GradleTask>> { Checkable<GradleTask>(false, it) }
    }) { tasks ->
      if (this.view !== view) return@executeAsync
      viewModel.tasks = tasks ?: emptyList()
      val paths = viewModel.tasks.mapTo(mutableSetOf()) { it.data.path }
      (viewModel.selected - paths).forEach(viewModel::deselect)
      viewModel.tasks.forEach { it.isChecked = it.data.path in viewModel.selected }
      viewModel.displayedChild =
          if (viewModel.tasks.isNotEmpty()) CHILD_TASKS else CHILD_PROJECT_NOT_INITIALIZED

      val adapter = RunTasksListAdapter(viewModel.tasks) { item ->
        if (item.isChecked) viewModel.select(item.data.path) else viewModel.deselect(item.data.path)
        updateSelection()
      }
      run.tasks.adapter = adapter
      if (viewModel.query.isNotEmpty()) adapter.filter(viewModel.query)
    }
  }

  private fun updateSelection() {
    binding.selectedCount.text = getString(string.ws_selected, viewModel.selected.size)
    binding.exec.isEnabled = viewModel.selected.isNotEmpty()
    run.clearSelection.isEnabled = binding.exec.isEnabled
  }

  private fun getWindowHeight(): Int {
    val height =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
          activity?.windowManager?.currentWindowMetrics?.bounds?.height()!!
        } else {
          val displayMetrics = DisplayMetrics()
          activity?.windowManager?.defaultDisplay?.getMetrics(displayMetrics)
          displayMetrics.heightPixels
        }
    return height
  }

  private fun projectDirOrNull(): java.io.File? =
      runCatching { IProjectManager.getInstance().projectDirPath }
          .getOrNull()
          ?.takeIf { it.isNotBlank() }
          ?.let { java.io.File(it) }

  private fun refreshTaskBackendButton() {
    if (!::binding.isInitialized) return
    val context = context ?: return
    val project = projectDirOrNull()
    val projectChoice = TaskBackendPrefs.getProject(context, project)
    val global = TaskBackendPrefs.getGlobal(context)
    val effective = projectChoice ?: global
    val label = if (effective == TaskBackendPrefs.BACKEND_UBUNTU) "Ubuntu" else "Termux"
    val scope =
        if (projectChoice != null) getString(string.task_backend_project)
        else getString(string.task_backend_global)
    binding.confirm.taskBackend.text =
        getString(string.task_backend_title) + ": " + label + " (" + scope + ")"
  }

  private fun showTaskBackendChooser() {
    val context = context ?: return
    val project = projectDirOrNull()
    val choices = arrayOf("Termux", "Ubuntu (proot)", getString(string.task_backend_global))
    com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
        .setTitle(string.task_backend_title)
        .setMessage(string.task_backend_hint)
        .setItems(choices) { _, which ->
          val value =
              when (which) {
                0 -> TaskBackendPrefs.BACKEND_TERMUX
                1 -> TaskBackendPrefs.BACKEND_UBUNTU
                else -> null
              }
          TaskBackendPrefs.setProject(context, project, value)
          refreshTaskBackendButton()
        }
        .show()
  }
}
