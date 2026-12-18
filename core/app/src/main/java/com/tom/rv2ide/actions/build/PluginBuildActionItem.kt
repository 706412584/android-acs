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

package com.tom.rv2ide.actions.build

import android.content.Context
import android.graphics.ColorFilter
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.tom.rv2ide.actions.ActionData
import com.tom.rv2ide.actions.ActionItem
import com.tom.rv2ide.actions.BaseBuildAction
import com.tom.rv2ide.actions.getContext
import com.tom.rv2ide.activities.editor.EditorHandlerActivity
import com.tom.rv2ide.adapters.EditorBottomSheetTabAdapter
import com.tom.rv2ide.resources.R
import com.tom.rv2ide.utils.resolveAttr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.appdevforall.codeonthego.plugins.extensions.CommandOutput
import org.appdevforall.codeonthego.plugins.extensions.CommandResult
import org.appdevforall.codeonthego.plugins.extensions.CommandSpec
import org.appdevforall.codeonthego.plugins.manager.build.PluginBuildActionManager
import org.appdevforall.codeonthego.plugins.manager.build.RegisteredBuildAction
import org.appdevforall.codeonthego.plugins.manager.core.PluginManager
import org.appdevforall.codeonthego.plugins.manager.ui.PluginDrawableResolver
import org.appdevforall.codeonthego.plugins.services.IdeCommandService

/**
 * 01 P1：把一个插件构建动作（`BuildActionExtension` 或 manifest `build_actions`）呈现为
 * 编辑器工具栏上的动作。移植自 CodeOnTheGo `PluginBuildActionItem`，适配 ACS 的底部面板
 * （`EditorBottomSheet.expand(TAB_BUILD_OUTPUT)`）与停止图标（`ic_stop_daemons`）。
 *
 * 运行中再次点击会取消该动作；输出写入 Build Output 面板（GradleTask 的输出由 tooling
 * server 自己流式写入，不再重复回显）。
 */
class PluginBuildActionItem(
    context: Context,
    private val registered: RegisteredBuildAction,
    override val order: Int,
) : BaseBuildAction() {
  override val id: String = "plugin.build.${registered.pluginId}.${registered.action.id}"

  init {
    label = registered.action.name
    icon = resolvePluginIcon(context)
    location = ActionItem.Location.EDITOR_TOOLBAR
    requiresUIThread = true
  }

  override fun prepare(data: ActionData) {
    val context = data.getActivity()
    if (context == null) {
      visible = false
      return
    }
    visible = true

    val manager = PluginBuildActionManager.getInstance()
    val isRunning = manager.isActionRunning(registered.pluginId, registered.action.id)

    if (isRunning) {
      label = "Cancel ${registered.action.name}"
      icon = ContextCompat.getDrawable(context, R.drawable.ic_stop_daemons)
      enabled = true
    } else {
      label = registered.action.name
      icon = resolvePluginIcon(context)
      enabled = true
    }
  }

  override fun createColorFilter(data: ActionData): ColorFilter? {
    val context = data.getContext() ?: return null
    val isRunning =
        PluginBuildActionManager.getInstance()
            .isActionRunning(registered.pluginId, registered.action.id)
    val attr = if (isRunning) R.attr.colorError else R.attr.colorOnSurface
    return PorterDuffColorFilter(context.resolveAttr(attr), PorterDuff.Mode.SRC_ATOP)
  }

  private fun resolvePluginIcon(fallbackContext: Context): Drawable? {
    val iconResId = registered.action.icon
    if (iconResId == null) {
      return ContextCompat.getDrawable(fallbackContext, R.drawable.ic_run_outline)
    }
    return PluginDrawableResolver.resolve(iconResId, registered.pluginId, fallbackContext)
        ?: ContextCompat.getDrawable(fallbackContext, R.drawable.ic_run_outline)
  }

  override suspend fun execAction(data: ActionData): Any {
    val manager = PluginBuildActionManager.getInstance()
    val pluginId = registered.pluginId
    val actionId = registered.action.id

    if (manager.isActionRunning(pluginId, actionId)) {
      manager.cancelAction(pluginId, actionId)
      data.getActivity()?.let { resetProgressIfIdle(it) }
      return true
    }

    val activity = data.getActivity() ?: return false
    val pluginManager = PluginManager.getInstance() ?: return false
    val loadedPlugin = pluginManager.getLoadedPlugin(pluginId) ?: return false
    val commandService = loadedPlugin.context.services.get(IdeCommandService::class.java) ?: return false

    val execution =
        runCatching { manager.executeAction(pluginId, actionId, commandService) }.getOrNull()
            ?: return false

    activity.editorViewModel.isBuildInProgress = true
    activity.content.bottomSheet.expand(EditorBottomSheetTabAdapter.TAB_BUILD_OUTPUT)
    // Gradle 任务的输出由 tooling server 直接流式写入面板（并在构建开始时清空面板），
    // 再写标题会被清掉，所以只在非 GradleTask 命令前写标题。
    val echoOutput = registered.action.command !is CommandSpec.GradleTask
    if (echoOutput) activity.appendBuildOutput("━━━ ${registered.action.name} ━━━")
    activity.invalidateOptionsMenu()

    activity.lifecycleScope.launch(Dispatchers.Default) {
      runCatching {
        execution.output.collect { output ->
          if (!echoOutput) return@collect
          val line =
              when (output) {
                is CommandOutput.StdOut -> output.line
                is CommandOutput.StdErr -> output.line
                is CommandOutput.ExitCode ->
                    if (output.code != 0) "Process failed with code ${output.code}" else null
              }
          if (line != null) {
            withContext(Dispatchers.Main) { activity.appendBuildOutput(line) }
          }
        }

        val result = execution.await()
        // 被拒绝或超时的任务没到过面板，原因写在这里。
        if (!echoOutput && result is CommandResult.Failure && result.exitCode == -1) {
          result.error?.let { withContext(Dispatchers.Main) { activity.appendBuildOutput(it) } }
        }
        manager.notifyActionCompleted(pluginId, actionId, result)
        withContext(Dispatchers.Main) { resetProgressIfIdle(activity) }
      }.onFailure { e ->
        if (e is CancellationException) {
          manager.cancelAction(pluginId, actionId)
          throw e
        }
        withContext(Dispatchers.Main) { resetProgressIfIdle(activity) }
      }
    }

    return true
  }

  private fun resetProgressIfIdle(activity: EditorHandlerActivity) {
    val manager = PluginBuildActionManager.getInstance()
    if (buildService?.isBuildInProgress != true && !manager.hasActiveExecutions()) {
      activity.editorViewModel.isBuildInProgress = false
    }
    activity.invalidateOptionsMenu()
  }
}
