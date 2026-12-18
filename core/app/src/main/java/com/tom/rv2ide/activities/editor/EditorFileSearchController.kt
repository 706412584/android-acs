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
package com.tom.rv2ide.activities.editor

import com.tom.rv2ide.commands.FileSearchController
import com.tom.rv2ide.fragments.sidebar.FileTreeFragment

/** 基于编辑器 Activity 的 [FileSearchController]：委托给侧栏里的 [FileTreeFragment]。 */
class EditorFileSearchController(private val activity: BaseEditorActivity) : FileSearchController {

  override val isSearchOpen: Boolean
    get() = fileTree()?.isSearchOpen() == true

  override fun openSearch() {
    fileTree()?.openSearch()
  }

  override fun closeSearch() {
    fileTree()?.closeSearch()
  }

  private fun fileTree(): FileTreeFragment? =
      runCatching { activity.getFileTreeFragment() }.getOrNull()
}
