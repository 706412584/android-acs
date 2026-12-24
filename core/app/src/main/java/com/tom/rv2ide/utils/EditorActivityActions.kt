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
package com.tom.rv2ide.utils

import android.content.Context
import com.tom.rv2ide.actions.ActionItem.Location.EDITOR_FILE_TABS
import com.tom.rv2ide.actions.ActionItem.Location.EDITOR_FILE_TREE
import com.tom.rv2ide.actions.ActionItem.Location.EDITOR_TOOLBAR
import com.tom.rv2ide.actions.ActionsRegistry
import com.tom.rv2ide.actions.build.CloudBuildAction
import com.tom.rv2ide.actions.build.PluginBuildActionItem
import com.tom.rv2ide.actions.build.ProjectSyncAction
import com.tom.rv2ide.actions.build.QuickRunWithCancellationAction
import com.tom.rv2ide.actions.build.RunTasksAction
import com.tom.rv2ide.actions.build.SlimBuildAction
import com.tom.rv2ide.actions.editor.CopyAction
import com.tom.rv2ide.actions.editor.CutAction
import com.tom.rv2ide.actions.editor.ExpandSelectionAction
import com.tom.rv2ide.actions.editor.ExtractAction
import com.tom.rv2ide.actions.editor.LongSelectAction
import com.tom.rv2ide.actions.editor.PasteAction
import com.tom.rv2ide.actions.editor.SelectAllAction
import com.tom.rv2ide.actions.etc.ColorSchemeMenu
import com.tom.rv2ide.actions.etc.DisconnectLogSendersAction
import com.tom.rv2ide.actions.etc.FindActionMenu
import com.tom.rv2ide.actions.etc.IdeConfigurationsAction
import com.tom.rv2ide.actions.etc.LaunchAppAction
import com.tom.rv2ide.actions.etc.PreviewLayoutAction
import com.tom.rv2ide.actions.etc.ReloadColorSchemesAction
import com.tom.rv2ide.actions.etc.TextActionMenuAction
import com.tom.rv2ide.actions.file.CloseAllFilesAction
import com.tom.rv2ide.actions.file.CloseFileAction
import com.tom.rv2ide.actions.file.CloseOtherFilesAction
import com.tom.rv2ide.actions.file.CreateLinkAction
import com.tom.rv2ide.actions.file.FormatCodeAction
import com.tom.rv2ide.actions.file.SaveFileAction
import com.tom.rv2ide.actions.filetree.CopyPathAction
import com.tom.rv2ide.actions.filetree.CreateFileLinkAction
import com.tom.rv2ide.actions.filetree.DeleteAction
import com.tom.rv2ide.actions.filetree.InstallFileAction
import com.tom.rv2ide.actions.filetree.NewFileAction
import com.tom.rv2ide.actions.filetree.NewFolderAction
import com.tom.rv2ide.actions.filetree.OpenUbuntuTerminalAction
import com.tom.rv2ide.actions.filetree.OpenWithAction
import com.tom.rv2ide.actions.filetree.RenameAction
import com.tom.rv2ide.actions.filetree.ViewNativeAssemblyAction
import com.tom.rv2ide.actions.text.RedoAction
import com.tom.rv2ide.actions.text.UndoAction

/**
 * Takes care of registering actions to the actions registry for the editor activity.
 *
 * @author Akash Yadav
 */
class EditorActivityActions {
  companion object {
    @JvmStatic
    fun register(context: Context) {
      clear()
      val registry = ActionsRegistry.getInstance()
      var order = 0

      // Toolbar actions
      registry.registerAction(UndoAction(context, order++))
      registry.registerAction(RedoAction(context, order++))
      registry.registerAction(QuickRunWithCancellationAction(context, order++))
      // 02 Quick Build：闪电按钮（实验门控，默认关闭；关闭时不注册，工具栏不出现）。
      if (com.tom.rv2ide.quickbuild.QuickBuildGate
          .isEnabled()
      ) {
        registry.registerAction(
          com.tom.rv2ide.actions.build
            .QuickBuildAction(context, order++),
        )
      }
      registry.registerAction(ColorSchemeMenu(context, order++))

      registry.registerAction(RunTasksAction(context, order++))
      registry.registerAction(TextActionMenuAction(context, order++))
      registry.registerAction(SaveFileAction(context, order++))
      registry.registerAction(PreviewLayoutAction(context, order++))
      registry.registerAction(FindActionMenu(context, order++))
      registry.registerAction(ProjectSyncAction(context, order++))
      // 云编译（GitHub Actions）——与上面几个构建动作同类，用户找「打包」时的第一落点。
      registry.registerAction(CloudBuildAction(context, order++))
      // 精简打包紧跟云编译：同属「打包」动作，区别是它在本地按次启用 R8。
      registry.registerAction(SlimBuildAction(context, order++))

      // registry.registerAction(ReloadColorSchemesAction(context, order++))
      registry.registerAction(DisconnectLogSendersAction(context, order++))
      registry.registerAction(LaunchAppAction(context, order++))
      registry.registerAction(IdeConfigurationsAction(context, order++))

      // 01 P1：插件构建动作（BuildActionExtension / manifest build_actions）注册到工具栏。
      order = registerPluginBuildActions(context, registry, order)

      // editor text actions
      registry.registerAction(ExtractAction(context, order++))
      registry.registerAction(ExpandSelectionAction(context, order++))
      registry.registerAction(SelectAllAction(context, order++))
      registry.registerAction(LongSelectAction(context, order++))
      registry.registerAction(CutAction(context, order++))
      registry.registerAction(ExtractAction(context, order++))
      registry.registerAction(CopyAction(context, order++))
      registry.registerAction(PasteAction(context, order++))
      registry.registerAction(FormatCodeAction(context, order++))

      // file tab actions
      registry.registerAction(CloseFileAction(context, order++))
      registry.registerAction(CloseOtherFilesAction(context, order++))
      registry.registerAction(CloseAllFilesAction(context, order++))
      registry.registerAction(CreateLinkAction(context, order++))

      // file tree actions
      registry.registerAction(CopyPathAction(context, order++))
      registry.registerAction(CreateFileLinkAction(context, order++))
      registry.registerAction(DeleteAction(context, order++))
      registry.registerAction(InstallFileAction(context, order++))
      registry.registerAction(NewFileAction(context, order++))
      registry.registerAction(NewFolderAction(context, order++))
      registry.registerAction(OpenWithAction(context, order++))
      registry.registerAction(OpenUbuntuTerminalAction(context, order++))
      registry.registerAction(ViewNativeAssemblyAction(context, order++))
      registry.registerAction(RenameAction(context, order++))
    }

    @JvmStatic
    fun clear() {
      // EDITOR_TEXT_ACTIONS should not be cleared as the language servers register actions there as
      // well
      val locations = arrayOf(EDITOR_TOOLBAR, EDITOR_FILE_TABS, EDITOR_FILE_TREE)
      val registry = ActionsRegistry.getInstance()
      locations.forEach(registry::clearActions)
    }

    /**
     * 01 P1：只重建插件构建动作（`plugin.build.*`），供插件加载完成或插件状态变化后刷新工具栏，
     * 不影响正在运行的内置动作。
     */
    @JvmStatic
    fun refreshPluginBuildActions(context: Context) {
      val registry = ActionsRegistry.getInstance()
      registry
        .getActions(EDITOR_TOOLBAR)
        .keys
        .filter { it.startsWith(PLUGIN_BUILD_ACTION_PREFIX) }
        .forEach { id -> registry.unregisterAction(id) }
      val nextOrder =
        registry
          .getActions(EDITOR_TOOLBAR)
          .values
          .maxOfOrNull { it.order }
          ?.plus(1) ?: 0
      registerPluginBuildActions(context, registry, nextOrder)
    }

    private const val PLUGIN_BUILD_ACTION_PREFIX = "plugin.build."

    /**
     * 注册 `PluginBuildActionManager.getAllBuildActions()` 返回的插件构建动作；单个插件动作
     * 注册失败只记日志，不影响其它动作。
     */
    @JvmStatic
    private fun registerPluginBuildActions(
      context: Context,
      registry: ActionsRegistry,
      startOrder: Int,
    ): Int {
      var order = startOrder
      org.appdevforall.codeonthego.plugins.manager.build.PluginBuildActionManager
        .getInstance()
        .getAllBuildActions()
        .forEach { registered ->
          runCatching { registry.registerAction(PluginBuildActionItem(context, registered, order++)) }
            .onFailure { e ->
              android.util.Log.w(
                "plugin_debug",
                "Failed to register build action: ${registered.action.id}",
                e,
              )
            }
        }
      return order
    }
  }
}
