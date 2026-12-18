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

import org.junit.Assert.assertSame
import org.junit.Test

/**
 * 要求：Esc 关闭最内层可见的东西。起始抽屉盖住编辑器，因此抽屉开着时 Esc 先到达抽屉条目，
 * 而不是编辑器里的 find 栏。
 */
class EditorDismissOrderTest {

  private class FakeDismissible(override val isShowing: Boolean) : Dismissible {
    override fun dismiss() = Unit
  }

  private val findBar = FakeDismissible(isShowing = true)
  private val fileTreeSearch = FakeDismissible(isShowing = false)
  private val drawer = FakeDismissible(isShowing = true)
  private val bottomPanel = FakeDismissible(isShowing = true)

  private val order =
      EditorDismissOrder(
          editorEntries = listOf(findBar),
          drawerEntries = listOf(fileTreeSearch, drawer),
          screenEntries = listOf(bottomPanel),
      )

  @Test
  fun drawerClosesBeforeHiddenFindBarWhileDrawerOpen() {
    val first = order.whileDrawerOpen().first { it.isShowing }

    assertSame(drawer, first)
  }

  @Test
  fun findBarClosesFirstWhileDrawerClosed() {
    val first = order.whileDrawerClosed().first { it.isShowing }

    assertSame(findBar, first)
  }

  @Test
  fun bottomPanelComesLastEitherWay() {
    assertSame(bottomPanel, order.whileDrawerOpen().last())
    assertSame(bottomPanel, order.whileDrawerClosed().last())
  }

  /** 要求：抽屉开着且文件树搜索也开着时，Esc 先关搜索（抽屉内层），再关抽屉。 */
  @Test
  fun fileTreeSearchClosesBeforeDrawerWhileDrawerOpen() {
    val searchShowing = FakeDismissible(isShowing = true)
    val openOrder =
        EditorDismissOrder(
            editorEntries = listOf(findBar),
            drawerEntries = listOf(searchShowing, drawer),
            screenEntries = listOf(bottomPanel),
        )

    val first = openOrder.whileDrawerOpen().first { it.isShowing }
    assertSame(searchShowing, first)
  }

  /** 要求：抽屉关闭时（搜索隐藏）Esc 仍先关编辑器 find 栏。 */
  @Test
  fun editorFindBarStillFirstWhileDrawerClosed() {
    val hiddenSearch = FakeDismissible(isShowing = false)
    val closedOrder =
        EditorDismissOrder(
            editorEntries = listOf(findBar),
            drawerEntries = listOf(hiddenSearch, drawer),
            screenEntries = listOf(bottomPanel),
        )

    val first = closedOrder.whileDrawerClosed().first { it.isShowing }
    assertSame(findBar, first)
  }
}
