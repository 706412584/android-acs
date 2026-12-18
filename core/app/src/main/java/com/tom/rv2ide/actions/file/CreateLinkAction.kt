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

package com.tom.rv2ide.actions.file

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import com.tom.rv2ide.actions.ActionData
import com.tom.rv2ide.actions.markInvisible
import com.tom.rv2ide.activities.editor.EditorHandlerActivity
import com.tom.rv2ide.deeplink.DeepLinkRequest
import com.tom.rv2ide.deeplink.projectsRoot
import com.tom.rv2ide.projects.IProjectManager
import com.tom.rv2ide.resources.R
import com.tom.rv2ide.utils.deepLinkTargetOfOpenProjectOrNull
import com.tom.rv2ide.utils.deepLinkTargetOfOpenProjectWithoutIo
import com.tom.rv2ide.utils.flashError
import com.tom.rv2ide.utils.flashSuccess
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory

/**
 * 把当前文件（及光标行列）的深链复制到剪贴板。读取侧是
 * [com.tom.rv2ide.activities.DeepLinkActivity]。
 */
class CreateLinkAction(context: Context, override val order: Int) : FileTabAction() {

  override val id: String = ID

  companion object {
    const val ID = "ide.editor.fileTab.createLink"

    private val log = LoggerFactory.getLogger(CreateLinkAction::class.java)

    /**
     * “该项目能否被链接命名”的判定缓存，按项目路径键控。只缓存字符串与布尔值，放在 companion 安全。
     *
     * <p>刻意不在 `destroy()` 清空：`EditorActivityLifecyclerObserver.onPause` 会清空并销毁全部动作，
     * `onResume` 重新注册；在此清空等于每次切前后台都丢缓存。改为每次查找裁剪到当前项目。
     */
    private val linkableProjects = ConcurrentHashMap<String, Boolean>()

    /** 正在做 canonical 化的路径集合，避免同一菜单反复打开时重复发起后台任务。 */
    private val canonicalisationsInFlight: MutableSet<String> = ConcurrentHashMap.newKeySet()
  }

  /**
   * 项目能否被链接命名；`null` 表示仍在后台判定中。
   *
   * <p>`prepare()` 必须同步返回，而完整规则需要 canonical 化（磁盘 I/O）。因此先走无 I/O 捷径
   * [deepLinkTargetOfOpenProjectWithoutIo]，只有路径文本不同的残余情形才转到 `actionScope` 后台。
   */
  private fun linkableProject(projectPath: String): Boolean? {
    if (linkableProjects.keys.any { it != projectPath }) {
      linkableProjects.keys.retainAll(setOf(projectPath))
    }
    linkableProjects[projectPath]?.let { return it }

    val root =
        try {
          projectsRoot()
        } catch (e: Exception) {
          log.warn("Cannot locate the projects directory, so nothing can be linked", e)
          return false
        }

    val projectName = File(projectPath).name
    deepLinkTargetOfOpenProjectWithoutIo(projectPath, projectName, root)?.let {
      linkableProjects[projectPath] = it
      return it
    }

    if (!canonicalisationsInFlight.add(projectPath)) return null

    val job =
        actionScope.launch(Dispatchers.IO) {
          val verdict =
              try {
                deepLinkTargetOfOpenProjectOrNull(projectPath, projectName, root)
              } catch (e: CancellationException) {
                throw e
              } catch (e: Exception) {
                log.warn("Could not determine whether the open project can be linked", e)
                null
              }
          if (verdict != null) {
            linkableProjects[projectPath] = verdict
          }
        }
    job.invokeOnCompletion { canonicalisationsInFlight.remove(projectPath) }
    return null
  }

  private val appContext: Context = context.applicationContext

  private val clipLabel: String =
      context.getString(R.string.clip_label_deeplink, context.getString(R.string.app_name))

  init {
    label = context.getString(R.string.action_create_link)
    icon = ContextCompat.getDrawable(context, R.drawable.ic_copy)
  }

  override fun prepare(data: ActionData) {
    super.prepare(data)
    if (!visible) {
      return
    }
    val activity = data.getActivity() ?: return
    if (urlFor(activity) == null) {
      markInvisible()
    }
  }

  override fun EditorHandlerActivity.doAction(data: ActionData): Boolean {
    // 重新计算而非复用 prepare 的结果：菜单可能已过期（标签关闭、项目重新同步）。
    val url =
        urlFor(this)
            ?: run {
              flashError(R.string.msg_deeplink_cannot_create)
              return false
            }
    copyToClipboard(url, clipLabel)
    flashSuccess(R.string.msg_deeplink_copied)
    return true
  }

  /** 最近一次构建的 URL 及其来源；一次菜单打开只编码/回读一次。 */
  private var lastBuilt: Pair<LinkTarget, String?>? = null

  private fun urlFor(activity: EditorHandlerActivity): String? {
    val target = linkTarget(activity) ?: return null
    lastBuilt?.let { (built, url) ->
      if (built == target) return url
    }
    val url = target.toUrl()
    lastBuilt = target to url
    return url
  }

  private data class LinkTarget(
      val projectName: String,
      val relativePath: String,
      val line: Int,
      val column: Int,
  ) {
    fun toUrl(): String? =
        DeepLinkRequest.buildUrl(
            projectName = projectName,
            filePath = relativePath,
            line = line,
            column = column,
        )
  }

  private fun linkTarget(activity: EditorHandlerActivity): LinkTarget? {
    val editorView = activity.getCurrentEditor() ?: return null
    val editor = editorView.editor ?: return null
    val file = editorView.file ?: return null

    // 多标签下优先编辑器自身所属项目，其次全局活跃项目。
    val projectDir =
        activity.editorViewModel.projectDir
            ?: IProjectManager.getInstance().projectDirOrNull
            ?: return null
    val projectPath = projectDir.absolutePath

    if (!DeepLinkRequest.isLinkableProjectName(projectDir.name)) {
      return null
    }
    val relativePath = projectRelativePathOrNull(projectDir, file) ?: return null

    // 深链只能命名 projectsRoot 的直系子目录；从其它位置打开的项目无法生成有效链接。
    if (linkableProject(projectPath) != true) {
      return null
    }

    val cursor = editor.cursor ?: return null
    val (line, column) = oneBasedCursorPosition(cursor.leftLine, cursor.leftColumn)
    return LinkTarget(
        projectName = projectDir.name,
        relativePath = relativePath,
        line = line,
        column = column,
    )
  }

  private fun copyToClipboard(text: String, label: String) {
    val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    if (clipboard != null) {
      clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    }
  }
}

/**
 * [file] 相对 [projectDir] 的 '/' 分隔路径；文件不在项目内时返回 null。
 *
 * <p>`relativeToOrNull` 对项目外文件会用 `..` 向上走而不是失败，因此必须检查结果包含关系。
 */
@VisibleForTesting
internal fun projectRelativePathOrNull(projectDir: File, file: File): String? {
  val relative = file.relativeToOrNull(projectDir)?.invariantSeparatorsPath ?: return null
  if (relative.isEmpty() || relative == ".." || relative.startsWith("../")) {
    return null
  }
  return relative
}

/** 编辑器 0-based 光标位置转链接携带的 1-based 行列。 */
@VisibleForTesting
internal fun oneBasedCursorPosition(
    zeroBasedLine: Int,
    zeroBasedColumn: Int,
): Pair<Int, Int> = (zeroBasedLine + 1) to (zeroBasedColumn + 1)
