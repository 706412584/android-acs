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

/**
 * 编辑器屏的 [Dismissible] 按 Esc 关闭的顺序，最内层在前。
 *
 * <p>起始抽屉盖住编辑器，所以抽屉开着时抽屉内条目要排在编辑器条目前面；否则 Esc 会先关掉
 * 藏在抽屉后面的 find 栏。
 *
 * @property editorEntries 编辑器内部的东西，例如弹窗与 find 栏。
 * @property drawerEntries 起始抽屉内的东西，最后一项是抽屉本身。
 * @property screenEntries 两者之外的东西，例如底部面板；永远排在最后。
 */
internal class EditorDismissOrder(
    private val editorEntries: List<Dismissible>,
    private val drawerEntries: List<Dismissible>,
    private val screenEntries: List<Dismissible>,
) {

  /** 起始抽屉打开时的关闭顺序。 */
  fun whileDrawerOpen(): List<Dismissible> = drawerEntries + editorEntries + screenEntries

  /** 起始抽屉关闭时的关闭顺序。 */
  fun whileDrawerClosed(): List<Dismissible> = editorEntries + drawerEntries + screenEntries
}
