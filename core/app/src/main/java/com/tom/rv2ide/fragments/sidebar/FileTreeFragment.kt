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
package com.tom.rv2ide.fragments.sidebar

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import androidx.core.view.WindowInsetsCompat.Type.statusBars
import androidx.core.view.updatePadding
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.transition.ChangeBounds
import androidx.transition.TransitionManager
import com.blankj.utilcode.util.SizeUtils
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import androidx.core.view.isVisible
import com.blankj.utilcode.util.ClipboardUtils
import com.tom.rv2ide.R
import com.tom.rv2ide.actions.filetree.CreateFileLinkAction
import com.tom.rv2ide.activities.editor.ProjectHandlerActivity
import com.tom.rv2ide.adapters.viewholders.FileTreeViewHolder
import com.tom.rv2ide.ui.WorkspaceViews
import com.tom.rv2ide.utils.flashSuccess
import com.tom.rv2ide.databinding.LayoutEditorFileTreeBinding
import com.tom.rv2ide.utils.ILogger
import com.tom.rv2ide.eventbus.events.filetree.FileClickEvent
import com.tom.rv2ide.eventbus.events.filetree.FileLongClickEvent
import com.tom.rv2ide.events.ExpandTreeNodeRequestEvent
import com.tom.rv2ide.events.ListProjectFilesRequestEvent
import com.tom.rv2ide.projects.IProjectManager
import com.tom.rv2ide.resources.R.drawable
import com.tom.rv2ide.tasks.TaskExecutor.executeAsync
import com.tom.rv2ide.tasks.callables.FileTreeCallable
import com.tom.rv2ide.tasks.callables.FileTreeCallable.SortFileName
import com.tom.rv2ide.tasks.callables.FileTreeCallable.SortFolder
import com.tom.rv2ide.utils.doOnApplyWindowInsets
import com.tom.rv2ide.viewmodel.FileTreeViewModel
import com.tom.rv2ide.viewmodel.EditorViewModel
import com.unnamed.b.atv.model.TreeNode
import com.unnamed.b.atv.model.TreeNode.TreeNodeClickListener
import com.unnamed.b.atv.model.TreeNode.TreeNodeLongClickListener
import com.unnamed.b.atv.view.AndroidTreeView
import java.io.File
import java.util.Arrays
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode.MAIN
import com.tom.rv2ide.activities.FileBrowserActivity
import com.tom.rv2ide.fragments.sidebar.utils.FileTree.DialogProjectSettings

class FileTreeFragment :
    BottomSheetDialogFragment(), TreeNodeClickListener, TreeNodeLongClickListener {

  private var binding: LayoutEditorFileTreeBinding? = null
  private var fileTreeView: AndroidTreeView? = null
  private var treeRoot: TreeNode? = null

  /** 当前文件搜索任务；输入变化时取消旧任务，避免结果乱序覆盖。 */
  private var searchJob: Job? = null

  private val viewModel by viewModels<FileTreeViewModel>(ownerProducer = { requireActivity() })
  private val editorViewModel by viewModels<EditorViewModel>(ownerProducer = { requireActivity() })

  override fun onCreateView(
      inflater: LayoutInflater,
      container: ViewGroup?,
      savedInstanceState: Bundle?,
  ): View {
    if (!EventBus.getDefault().isRegistered(this)) {
      EventBus.getDefault().register(this)
    }

    binding = LayoutEditorFileTreeBinding.inflate(inflater, container, false)
    binding?.root?.doOnApplyWindowInsets { view, insets, _, _ ->
      insets.getInsets(statusBars()).apply { view.updatePadding(top = top + SizeUtils.dp2px(8f)) }
    }
    return binding!!.root
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    editorViewModel.observeCurrentFile(viewLifecycleOwner) { updateCurrentFile() }
    listProjectFiles()

    // 无项目时 projectDirPath 会抛异常（本 fragment 挂载即崩）。无项目就不显示项目名。
    binding?.fileTreeLabel?.text =
        IProjectManager.getInstance().projectDirOrNull?.name?.toString().orEmpty()
    
    binding?.folderBrowser?.setOnClickListener {
        val intent = Intent(requireContext(), FileBrowserActivity::class.java)
        startActivity(intent)
    }
    binding?.projectSettings?.setOnClickListener {
        DialogProjectSettings(requireContext()).show()
    }

    binding?.fileSearchInput?.addTextChangedListener(
        object : TextWatcher {
          override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

          override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

          override fun afterTextChanged(s: Editable?) {
            runSearch(s?.toString().orEmpty())
          }
        })
    val colors = com.tom.rv2ide.ui.WorkspaceStyle(requireContext())
    binding?.apply {
      root.setBackgroundColor(colors.page)
      colors.field(fileSearchBox)
      fileSearchCount.setTextColor(colors.muted)
      fileSearchClose.setOnClickListener { if (isSearchOpen()) closeSearch() else openSearch() }
      searchContents.setTextColor(colors.hot)
      searchContents.setOnClickListener {
        val editor = activity as? ProjectHandlerActivity ?: return@setOnClickListener
        if (IProjectManager.getInstance().getWorkspace()?.getSubProjects().isNullOrEmpty()) return@setOnClickListener
        closeSearch()
        editor.findInProjectDialog.show()
      }
    }
  }

  /** 文件树搜索是否打开。 */
  fun isSearchOpen(): Boolean = binding?.fileSearchBar?.visibility == View.VISIBLE

  /** 打开搜索栏并聚焦输入框，隐藏文件树。 */
  fun openSearch() {
    val currentBinding = binding ?: return
    currentBinding.horizontalCroll.visibility = View.GONE
    currentBinding.loading.visibility = View.GONE
    currentBinding.fileSearchClose.setIconResource(R.drawable.ic_close)
    currentBinding.fileSearchClose.contentDescription = getString(R.string.command_dismiss)
    currentBinding.searchContents.isVisible = activity is ProjectHandlerActivity &&
        !IProjectManager.getInstance().getWorkspace()?.getSubProjects().isNullOrEmpty()
    currentBinding.fileSearchBar.visibility = View.VISIBLE
    currentBinding.fileSearchResults.visibility = View.VISIBLE
    currentBinding.fileSearchInput.requestFocus()
    currentBinding.fileSearchInput.selectAll()
    context?.getSystemService(Context.INPUT_METHOD_SERVICE)?.let {
      (it as? InputMethodManager)
          ?.showSoftInput(currentBinding.fileSearchInput, InputMethodManager.SHOW_IMPLICIT)
    }
  }

  /** 关闭搜索栏并恢复文件树。 */
  fun closeSearch() {
    searchJob?.cancel()
    searchJob = null
    val currentBinding = binding ?: return
    // 先清空避免触发一次无谓搜索；TextWatcher 仍会收到空串并清空 adapter。
    if (currentBinding.fileSearchInput.text?.isNotEmpty() == true) {
      currentBinding.fileSearchInput.setText("")
    }
    currentBinding.fileSearchClose.setIconResource(R.drawable.ic_search)
    currentBinding.fileSearchClose.contentDescription = getString(R.string.command_find_files)
    currentBinding.searchContents.isVisible = false
    currentBinding.fileSearchBar.visibility = View.GONE
    currentBinding.fileSearchResults.visibility = View.GONE
    currentBinding.fileSearchResults.adapter = null
    currentBinding.horizontalCroll.visibility = View.VISIBLE
    currentBinding.fileSearchInput.clearFocus()
    context?.getSystemService(Context.INPUT_METHOD_SERVICE)?.let {
      (it as? InputMethodManager)?.hideSoftInputFromWindow(currentBinding.fileSearchInput.windowToken, 0)
    }
  }

  private fun runSearch(query: String) {
    searchJob?.cancel()
    searchJob = null
    val currentBinding = binding ?: return
    currentBinding.fileSearchCount.text = ""
    if (query.isBlank()) {
      currentBinding.fileSearchResults.adapter = null
      return
    }
    val projectDir = IProjectManager.getInstance().projectDirOrNull ?: return
    val projectPath = projectDir.absolutePath
    searchJob =
        viewLifecycleOwner.lifecycleScope.launch {
          val matches = withContext(Dispatchers.IO) { findFiles(projectDir, query) }
          if (binding == null || !isSearchOpen()) return@launch
          if (IProjectManager.getInstance().projectDirOrNull?.absolutePath != projectPath) {
            return@launch
          }
          if (currentBinding.fileSearchInput.text?.toString().orEmpty() != query) return@launch
          val ctx = context ?: return@launch
          val ui = WorkspaceViews(ctx)
          currentBinding.fileSearchCount.text = getString(R.string.ws_files, matches.size)
          currentBinding.fileSearchResults.adapter = object : ArrayAdapter<File>(ctx, 0, matches) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View = with(ui) {
              val file = matches[position]
              val relative = file.relativeTo(projectDir)
              val path = relative.parent ?: projectDir.name
              val start = file.name.indexOf(query, ignoreCase = true)
              val name = SpannableString(file.name).apply {
                setSpan(ForegroundColorSpan(style.hot), start, start + query.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(BackgroundColorSpan(style.tint), start, start + query.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
              }
              fun open() {
                val event = FileClickEvent(file)
                event.put(Context::class.java, ctx)
                EventBus.getDefault().post(event)
              }
              val kotlin = file.extension in setOf("kt", "kts")
              val image = if (kotlin) R.drawable.ic_file_kotlin else R.drawable.ic_code
              val more = moreActions {
                sheet(file.name, path, image) { dialog ->
                  addView(row(getString(R.string.ws_open_file), "", R.drawable.ic_file, style.muted, style.low, last = false) {
                    dialog.dismiss()
                    open()
                  })
                  CreateFileLinkAction.urlForFile(file)?.let { url ->
                    addView(row(getString(R.string.action_create_link), getString(R.string.ws_link_hint),
                        R.drawable.ic_open_external, first = false, last = false) {
                      dialog.dismiss()
                      ClipboardUtils.copyText("[AndroidIDE-ACS] Link", url)
                      flashSuccess(R.string.msg_deeplink_copied)
                    })
                  }
                  addView(row(getString(R.string.ws_relative), "", R.drawable.ic_copy, style.blue, style.ice, first = false) {
                    dialog.dismiss()
                    ClipboardUtils.copyText(relative.path)
                    flashSuccess(R.string.copied)
                  })
                }
              }
              row(name, path, image, if (kotlin) style.violet else style.blue,
                  if (kotlin) style.lilac else style.ice, position == 0, position == matches.lastIndex, more, ::open)
            }
          }
        }
  }

  private fun findFiles(root: File, query: String): List<File> {
    val results = mutableListOf<File>()
    val stack = ArrayDeque<File>()
    stack.addLast(root)
    while (stack.isNotEmpty() && results.size < MAX_SEARCH_RESULTS) {
      val dir = stack.removeLast()
      val children = dir.listFiles() ?: continue
      for (child in children) {
        if (child.isDirectory) {
          if (child.name !in SKIPPED_SEARCH_DIRS) stack.addLast(child)
        } else if (child.name.contains(query, ignoreCase = true)) {
          results.add(child)
          if (results.size >= MAX_SEARCH_RESULTS) break
        }
      }
    }
    return results
  }

  override fun onDestroyView() {
    super.onDestroyView()
    EventBus.getDefault().unregister(this)

    saveTreeState()

    binding = null
    fileTreeView = null
    treeRoot = null
  }

  override fun onDestroy() {
      super.onDestroy()
      com.tom.rv2ide.utils.EditorSidebarActions.removeFragmentFromCache("ide.editor.sidebar.fileTree")
  }
  
  fun saveTreeState() {
    viewModel.saveState(fileTreeView)
  }

  override fun onClick(node: TreeNode, p2: Any) {
    val file = p2 as File
    if (!file.exists()) {
      return
    }
    if (file.isDirectory) {
      if (node.isExpanded) {
        collapseNode(node)
      } else {
        setLoading(node)
        listNode(node) { expandNode(node) }
      }
    }
    val event = FileClickEvent(file)
    event.put(Context::class.java, requireContext())
    EventBus.getDefault().post(event)
  }

  private fun updateChevron(node: TreeNode) {
    if (node.viewHolder is FileTreeViewHolder) {
      (node.viewHolder as FileTreeViewHolder).updateChevron(node.isExpanded)
    }
  }

  private fun expandNode(node: TreeNode, animate: Boolean = true) {
    if (fileTreeView == null) {
      return
    }
    if (animate) {
      TransitionManager.beginDelayedTransition(binding!!.root, ChangeBounds())
    }
    fileTreeView!!.expandNode(node)
    updateChevron(node)
    updateCurrentFile()
  }

  private fun collapseNode(node: TreeNode, animate: Boolean = true) {
    if (fileTreeView == null) {
      return
    }
    if (animate) {
      TransitionManager.beginDelayedTransition(binding!!.root, ChangeBounds())
    }
    fileTreeView!!.collapseNode(node)
    updateChevron(node)
  }

  private fun setLoading(node: TreeNode) {
    if (node.viewHolder is FileTreeViewHolder) {
      (node.viewHolder as FileTreeViewHolder).setLoading(true)
    }
  }

  private fun listNode(node: TreeNode, whenDone: Runnable) {
    val root = treeRoot ?: return
    val folder = node.value
    node.isExpanded = false
    executeAsync({
      // 后台只列目录；主线程可能正在遍历同一棵树以恢复展开状态或高亮文件。
      val levels = mutableListOf<Array<File>>()
      var directory = folder
      while (true) {
        val files = directory.listFiles() ?: break
        Arrays.sort(files, SortFileName())
        Arrays.sort(files, SortFolder())
        levels.add(files)
        directory = files.singleOrNull()?.takeIf { it.isDirectory } ?: break
      }
      levels
    }) { levels ->
      if (root !== treeRoot || levels == null) return@executeAsync
      val ctx = context ?: return@executeAsync
      var parent = node
      parent.deleteAllChildren()
      levels.forEachIndexed { depth, files ->
        if (depth > 0) parent = parent.childAt(0).apply { isExpanded = true }
        for (file in files) {
          parent.addChild(TreeNode(file).apply { viewHolder = FileTreeViewHolder(ctx) }, false)
        }
      }
      whenDone.run()
    }
  }

  override fun onLongClick(node: TreeNode, value: Any): Boolean {
    val event = FileLongClickEvent((value as File))
    event.put(Context::class.java, requireContext())
    event.put(TreeNode::class.java, node)
    EventBus.getDefault().post(event)
    return true
  }

  @Suppress("unused", "UNUSED_PARAMETER")
  @Subscribe(threadMode = MAIN)
  fun onGetListFilesRequested(event: ListProjectFilesRequestEvent?) {
    if (!isVisible || context == null) {
      return
    }
    listProjectFiles()
  }

  @Suppress("unused")
  @Subscribe(threadMode = MAIN)
  fun onGetExpandTreeNodeRequest(event: ExpandTreeNodeRequestEvent) {
    if (!isVisible || context == null) {
      return
    } else {
      event.node
    }
    expandNode(event.node)
  }

  fun listProjectFiles() {
    if (binding == null) {
      // Fragment has been destroyed
      return
    }
    // 无项目时返回——projectDir 未设置会抛异常，此时没有文件树可展示。
    val projectDir = IProjectManager.getInstance().projectDirOrNull
    ILogger.ROOT.info(
        "[ProjectTab] FileTreeFragment.listProjectFiles: projectDir={} binding={}",
        projectDir?.absolutePath,
        binding != null)
    if (projectDir == null) {
      return
    }

    // 标题也在这里更新：多标签页切换项目不会重建本 fragment（onViewCreated 只跑一次），
    // 否则标题会一直停留在第一次打开的项目名上。
    binding?.fileTreeLabel?.text = projectDir.name

    val rootNode = TreeNode(File(""))
    rootNode.viewHolder = FileTreeViewHolder(requireContext())

    val projectRoot = TreeNode.root(projectDir)
    projectRoot.viewHolder = FileTreeViewHolder(context)
    rootNode.addChild(projectRoot, false)

    binding!!.horizontalCroll.visibility = View.GONE
    binding!!.horizontalCroll.visibility = View.VISIBLE
    executeAsync(FileTreeCallable(context, projectRoot, projectDir)) {
      if (binding == null) {
        // Fragment has been destroyed
        return@executeAsync
      }
      binding!!.horizontalCroll.visibility = View.VISIBLE
      binding!!.loading.visibility = View.GONE
      val tree = createTreeView(rootNode)
      if (tree != null) {
        tree.setUseAutoToggle(false)
        tree.setDefaultNodeClickListener(this@FileTreeFragment)
        tree.setDefaultNodeLongClickListener(this@FileTreeFragment)
        binding!!.horizontalCroll.removeAllViews()
        val view = tree.view
        binding!!.horizontalCroll.addView(view)
        view.post { tryRestoreState(rootNode) }
      }
    }
  }

  private fun createTreeView(node: TreeNode): AndroidTreeView? {
    return if (context == null) {
      null
    } else AndroidTreeView(context, node, drawable.bg_ripple).also {
      fileTreeView = it
      treeRoot = node
    }
  }

  private fun updateCurrentFile() {
    val currentFile = editorViewModel.getCurrentFile()
    fun updateNode(node: TreeNode) {
      (node.viewHolder as? FileTreeViewHolder)?.setActivated(node.value == currentFile)
      if (node.isExpanded) node.children.forEach(::updateNode)
    }
    treeRoot?.children?.forEach(::updateNode)
  }

  private fun tryRestoreState(rootNode: TreeNode, state: String? = viewModel.savedState) {
    if (rootNode !== treeRoot) return
    if (!TextUtils.isEmpty(state) && fileTreeView != null) {
      fileTreeView!!.collapseAll()
      val openNodes =
          state!!.split(AndroidTreeView.NODES_PATH_SEPARATOR.toRegex()).dropLastWhile {
            it.isEmpty()
          }
      restoreNodeState(rootNode, HashSet(openNodes))
    }

    if (rootNode.children.isNotEmpty()) {
      rootNode.childAt(0)?.let { projectRoot -> expandNode(projectRoot, false) }
    }
  }

  private fun restoreNodeState(root: TreeNode, openNodes: Set<String>) {
    val children = root.children
    var i = 0
    val childrenSize = children.size
    while (i < childrenSize) {
      val node = children[i]
      if (openNodes.contains(node.path)) {
        listNode(node) {
          expandNode(node, false)
          restoreNodeState(node, openNodes)
        }
      }
      i++
    }
  }

  companion object {

    // Should be same as defined in layout/activity_editor.xml
    const val TAG = "editor.fileTree"

    /** 搜索结果上限，避免超大工程一次填充过多行。 */
    private const val MAX_SEARCH_RESULTS = 200

    /** 搜索时跳过的目录：构建产物与版本库元数据。 */
    private val SKIPPED_SEARCH_DIRS = setOf(".git", "build", ".gradle")

    @JvmStatic
    fun newInstance(): FileTreeFragment {
      return FileTreeFragment()
    }
  }
}
