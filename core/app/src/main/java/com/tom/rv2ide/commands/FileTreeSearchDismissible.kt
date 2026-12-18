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
package com.tom.rv2ide.commands

import com.tom.rv2ide.actions.sidebar.FileTreeSidebarAction

/**
 * Esc 关闭链里的文件树搜索条目：仅当侧栏打开在文件树且搜索打开时显示。
 *
 * <p>排在抽屉条目之前，使 Esc 先关搜索、再关抽屉（抽屉盖住编辑器，抽屉内层要更靠前）。
 */
class FileTreeSearchDismissible(
    private val navigator: SidebarNavigator,
    private val search: FileSearchController,
) : Dismissible {

  override val isShowing: Boolean
    get() = navigator.isOpenOn(FileTreeSidebarAction.ID) && search.isSearchOpen

  override fun dismiss() {
    search.closeSearch()
  }
}
