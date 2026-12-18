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
package com.tom.rv2ide.activities.editor

import androidx.core.view.GravityCompat
import com.tom.rv2ide.actions.ActionItem
import com.tom.rv2ide.actions.ActionsRegistry
import com.tom.rv2ide.actions.SidebarActionItem
import com.tom.rv2ide.commands.SidebarNavigator
import com.tom.rv2ide.fragments.sidebar.EditorSidebarFragment

/**
 * 基于编辑器 Activity 的 [SidebarNavigator] 实现：抽屉开合走 `editorDrawerLayout`，
 * 切页走 [EditorSidebarFragment.selectPage]。
 */
class EditorSidebarNavigator(private val activity: BaseEditorActivity) : SidebarNavigator {

  override fun hasDestination(destination: String): Boolean {
    val action =
        ActionsRegistry.getInstance()
            .findAction(ActionItem.Location.EDITOR_SIDEBAR, destination) as? SidebarActionItem
            ?: return false
    return action.fragmentClass != null
  }

  override fun isOpenOn(destination: String): Boolean {
    if (!isDrawerOpen()) return false
    return sidebarFragment()?.currentDestination() == destination
  }

  override fun open(destination: String) {
    sidebarFragment()?.selectPage(destination)
    activity.binding.editorDrawerLayout.openDrawer(GravityCompat.START)
    activity.editorViewModel.startDrawerOpened = true
  }

  override fun close() {
    activity.binding.editorDrawerLayout.closeDrawer(GravityCompat.START)
    activity.editorViewModel.startDrawerOpened = false
  }

  private fun isDrawerOpen(): Boolean =
      activity.binding.editorDrawerLayout.isDrawerOpen(GravityCompat.START)

  private fun sidebarFragment(): EditorSidebarFragment? =
      runCatching { activity.binding.drawerSidebar.getFragment<EditorSidebarFragment>() }
          .getOrNull()
}
