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
package com.tom.rv2ide.commands

import java.io.File

/**
 * 打开/关闭编辑器侧栏抽屉到指定目的地。
 *
 * <p>移植自 CoGo 的 `commands/EditorCapabilities.kt`。命令通过接口取能力，不向下强转 Activity。
 */
interface SidebarNavigator {

  /** 侧栏能否显示 [destination]（侧栏 action 的路由/ID）。 */
  fun hasDestination(destination: String): Boolean

  /** 侧栏是否正打开并显示 [destination]。 */
  fun isOpenOn(destination: String): Boolean

  /** 打开侧栏并显示 [destination]。 */
  fun open(destination: String)

  /** 关闭侧栏。 */
  fun close()
}

/** 展开/收起编辑器底部面板到指定 tab。 */
interface BottomPanelController {

  /** 底部面板是否完全展开且选中 [tab]。 */
  fun isExpandedOn(tab: Int): Boolean

  /** 展开底部面板并选中 [tab]。 */
  fun expand(tab: Int)

  /** 收起底部面板。 */
  fun collapse()
}

/** 文件树的文件搜索（Phase 3 接入；接口先按 CoGo 形态保留）。 */
interface FileSearchController {

  /** 文件树搜索是否打开。 */
  val isSearchOpen: Boolean

  /** 打开搜索并聚焦输入框，无论文件树是否已显示。 */
  fun openSearch()

  /** 关闭搜索并把焦点还给侧栏（侧栏保持打开）。 */
  fun closeSearch()
}

/** 屏幕上可被 Esc 关闭的东西，例如弹窗或面板。 */
interface Dismissible {

  /** 当前是否显示。 */
  val isShowing: Boolean

  /** 关闭它。 */
  fun dismiss()
}

/** 在编辑器中打开文件。 */
fun interface EditorFileOpener {
  /** 在编辑器标签页中打开 [file]。 */
  fun open(file: File)
}
