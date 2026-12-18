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

import com.tom.rv2ide.commands.BottomPanelController

/**
 * 基于编辑器 Activity 底部面板（[com.tom.rv2ide.ui.EditorBottomSheet]）的
 * [BottomPanelController] 实现。
 */
class EditorBottomPanelController(private val activity: BaseEditorActivity) :
    BottomPanelController {

  private val sheet
    get() = activity.content.bottomSheet

  override fun isExpandedOn(tab: Int): Boolean = sheet.isExpandedOn(tab)

  override fun expand(tab: Int) = sheet.expand(tab)

  override fun collapse() = sheet.collapse()
}
